/*
 * Copyright 2025 Narra Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.mienaiknife.narra.data.repositories

import android.content.Context
import android.text.format.Formatter
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.mienaiknife.narra.R
import com.mienaiknife.narra.data.NetworkConstants
import com.mienaiknife.narra.data.local.dao.TtsModelDao
import com.mienaiknife.narra.data.local.entities.TtsModelEntity
import com.mienaiknife.narra.data.models.TtsModelCatalog
import com.mienaiknife.narra.data.workers.DownloadWorker
import com.mienaiknife.narra.domain.NarraError
import com.mienaiknife.narra.domain.models.TtsModel
import com.mienaiknife.narra.domain.pronunciation.ArpabetToIpa
import com.mienaiknife.narra.domain.pronunciation.PronunciationValidator
import com.mienaiknife.narra.domain.repository.CustomPronunciationRepository
import com.mienaiknife.narra.domain.repository.ModelRepository
import com.mienaiknife.narra.utils.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ttsModelDao: TtsModelDao,
    private val okHttpClient: OkHttpClient,
    private val workManager: WorkManager,
    private val customPronunciationRepository: CustomPronunciationRepository,
) : ModelRepository {

    private val modelsDir = File(context.filesDir, "tts_models")
    private val lexiconsDir = File(modelsDir, "lexicons")
    private val alignersDir = File(modelsDir, "forced_aligners")

    /**
     * Lexicons are shared between models, so a model download and an engine initialization can
     * race for the same file. Serialize writes; readers are fine once the file is renamed into
     * place.
     */
    private val lexiconMutex = Mutex()

    /** Forced aligners are shared per language, so only one install may start at a time. */
    private val alignerMutex = Mutex()

    private companion object {
        /** Same key separator as the lexicon format, used to build the override revision. */
        const val REVISION_SEPARATOR = "||"

        /**
         * Free space kept in reserve so a write that lands right after the check can still record
         * progress and — more importantly — the error that explains the failure.
         */
        const val STORAGE_HEADROOM_BYTES = 8L * 1024 * 1024

        /** Minimum progress change reported while extracting; avoids a database write per block. */
        const val EXTRACTION_PROGRESS_STEP = 0.01f

        /**
         * Expected extracted size as a multiple of the archive's download size. Measured from the
         * released bundles: Kokoro 1.155, Piper Amy 1.209, Matcha Icefall 1.200. Used only to
         * reject downloads that can never fit; the per-entry check during extraction is the
         * guarantee.
         */
        const val ARCHIVE_EXPANSION_RATIO = 1.25f

        const val ARCHIVE_FILE_NAME = "archive.tar.bz2"

        /**
         * Buffer for archive reads and entry writes. bzip2 reads the compressed stream one byte at
         * a time, so without this every byte of a 47–100 MB archive is a `read(2)` syscall.
         */
        const val STREAM_BUFFER_BYTES = 64 * 1024

        /**
         * Suffix of a half-extracted aligner tree. It is renamed into place only after every file
         * is written, so the engine never opens a partial model.
         */
        const val ALIGNER_STAGING_SUFFIX = ".staging"

        /**
         * The 2.x frontend reads lexicons instead of espeak-ng, so the bundled `espeak-ng-data`
         * tree is never opened. Skipping it saves ~18 MB and several hundred file writes per
         * install.
         */
        const val UNUSED_ARCHIVE_SEGMENT = "espeak-ng-data/"
    }

    init {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
    }

    override fun getAvailableModels(): Flow<List<TtsModel>> = ttsModelDao.getAllModels().map { entities ->
        entities.map { it.toDomain() }
    }

    override suspend fun ensureDefaultModelsInitialized() = withContext(Dispatchers.IO) {
        TtsModelCatalog.defaultModels.forEach { model ->
            val entity = TtsModelEntity.fromDomain(model)
            if (ttsModelDao.getModelById(model.id) == null) {
                // New catalog entries must reach installs that already have a database.
                ttsModelDao.insertModel(entity)
            } else {
                // Refresh catalog metadata without touching install state or the selected speaker.
                ttsModelDao.updateCatalogMetadata(entity)
            }
        }
    }

    override fun enqueueDownload(modelId: String) {
        android.util.Log.i("ModelRepository", "Enqueuing download for $modelId")
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val downloadRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf("modelId" to modelId))
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                1,
                java.util.concurrent.TimeUnit.MINUTES,
            )
            .build()

        // KEEP: don't cancel an in-flight download when the user re-enqueues the same model.
        workManager.enqueueUniqueWork(
            "download_$modelId",
            ExistingWorkPolicy.KEEP,
            downloadRequest,
        )
    }

    override suspend fun cancelDownload(modelId: String) {
        Log.i("ModelRepository", "Cancelling download for $modelId")
        workManager.cancelUniqueWork("download_$modelId")
        // The worker may already be gone (for example it failed while the database was unwritable),
        // so reset the row here as well instead of relying on its cancellation handler.
        recordDownloadState(modelId, null)
    }

    override suspend fun downloadModel(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        android.util.Log.i("ModelRepository", "START downloadModel: $modelId")

        val entity = ttsModelDao.getModelById(modelId) ?: return@withContext Result.failure(NarraError.Model.NotFound())
        val model = entity.toDomain()

        val targetDir = File(modelsDir, modelId)
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        val wasInstalled = model.isDownloaded

        try {
            // Ensure progress is at least slightly above 0 so UI shows progress bar immediately
            ttsModelDao.updateProgress(modelId, 0.01f)
            ttsModelDao.updateError(modelId, null)

            val isArchive = model.modelUrl.endsWith(".tar.bz2")
            val extraFiles = model.extraUrls.toList()

            if (isArchive) {
                val archiveFile = File(targetDir, ARCHIVE_FILE_NAME)
                android.util.Log.i("ModelRepository", "Downloading archive: ${model.modelUrl}")
                downloadFile(model.modelUrl, archiveFile, ARCHIVE_EXPANSION_RATIO) { progress ->
                    yield()
                    // Download accounts for 0% -> 40% of total progress
                    val overallProgress = progress * 0.40f
                    ttsModelDao.updateProgress(modelId, overallProgress.coerceAtLeast(0.01f))
                    android.util.Log.i("ModelRepository", "Download progress: $overallProgress")
                }

                android.util.Log.i("ModelRepository", "Extracting archive...")
                extractTarBz2(archiveFile, targetDir) { extractProgress ->
                    // Extraction accounts for 40% -> 85% of total progress
                    val overallProgress = 0.40f + (extractProgress * 0.45f)
                    ttsModelDao.updateProgress(modelId, overallProgress)
                }
                archiveFile.delete()

                android.util.Log.i("ModelRepository", "Moving model files...")
                findAndMoveModelFiles(targetDir)
                // Cleanup/move accounts for 85% -> 95%
                ttsModelDao.updateProgress(modelId, 0.95f)
            } else {
                val targetFile = File(targetDir, "model.onnx")
                android.util.Log.i("ModelRepository", "Downloading model file: ${model.modelUrl}")
                downloadFile(model.modelUrl, targetFile) { progress ->
                    yield()
                    ttsModelDao.updateProgress(modelId, progress.coerceIn(0.01f, 1.0f))
                    android.util.Log.i("ModelRepository", "Download progress: $progress")
                }

                if (model.tokensUrl.isNotEmpty()) {
                    val tokensFile = File(targetDir, "tokens.txt")
                    android.util.Log.i("ModelRepository", "Downloading tokens file: ${model.tokensUrl}")
                    downloadFile(model.tokensUrl, tokensFile) { progress ->
                        yield()
                        ttsModelDao.updateProgress(modelId, progress.coerceIn(0.01f, 1.0f))
                        android.util.Log.i("ModelRepository", "Download progress: $progress")
                    }
                }
            }

            // Download extra files (like voices.bin or vocoder.onnx)
            extraFiles.forEach { (fileName, url) ->
                val targetFile = File(targetDir, fileName)
                android.util.Log.i("ModelRepository", "Downloading extra file: $url")
                downloadFile(url, targetFile) { progress ->
                    yield()
                    ttsModelDao.updateProgress(modelId, progress.coerceIn(0.01f, 1.0f))
                    android.util.Log.i("ModelRepository", "Download progress: $progress")
                }
            }

            // Sherpa-ONNX 2.x needs a pronunciation lexicon. It is shared per language, so reuse
            // the file if another model (or an earlier engine init) already downloaded it.
            // Lexicon download = 95% -> 100%.
            ensureLexiconFile(model.language) { progress ->
                yield()
                ttsModelDao.updateProgress(modelId, 0.95f + progress * 0.05f)
            }

            // Extra files / final cleanup = 95% -> 100%
            ttsModelDao.updateProgress(modelId, 1.0f)
            ttsModelDao.updateDownloadStatus(modelId, true, targetDir.absolutePath)
            android.util.Log.i("ModelRepository", "FINISHED downloadModel: $modelId Success")
            Result.success(Unit)
        } catch (e: CancellationException) {
            android.util.Log.i("ModelRepository", "Download cancelled for $modelId")
            recordDownloadState(modelId, null)
            throw e
        } catch (e: NarraError) {
            android.util.Log.e("ModelRepository", "Failed to download model $modelId", e)
            handleDownloadFailure(modelId, targetDir, wasInstalled, e)
            Result.failure(e)
        } catch (e: Exception) {
            android.util.Log.e("ModelRepository", "Failed to download model $modelId", e)
            val error = if (e.isDiskFull()) {
                NarraError.Storage.DiskFull(context.getString(R.string.settings_voices_error_storage_generic))
            } else {
                NarraError.Model.DownloadFailed(e.message)
            }
            handleDownloadFailure(modelId, targetDir, wasInstalled, error)
            Result.failure(error)
        }
    }

    /**
     * Leaves an install in a state the user can act on: frees staged files when the volume is full,
     * clears the progress bar, and records the error so the card offers "download" again instead of
     * showing a spinner nothing is driving.
     */
    private suspend fun handleDownloadFailure(
        modelId: String,
        targetDir: File,
        wasInstalled: Boolean,
        error: Throwable,
    ) {
        if (error.isDiskFull()) {
            try {
                // An installed model still owns its extracted files, so only drop the archive.
                if (wasInstalled) {
                    File(targetDir, ARCHIVE_FILE_NAME).delete()
                } else {
                    // The staged archive and any half-extracted tree are only good for reclaiming
                    // space; the user has to free room before retrying anyway.
                    targetDir.deleteRecursively()
                }
            } catch (cleanup: Exception) {
                Log.e("ModelRepository", "Could not clean up failed download for $modelId", cleanup)
            }
        }
        recordDownloadState(modelId, error.message ?: "Unknown error")
    }

    private suspend fun recordDownloadState(modelId: String, message: String?) {
        // Persisting the failure can itself fail when the volume is full. The worker must still see
        // the failed result instead of an exception that hides the real cause. NonCancellable keeps
        // the reset working when this runs from the cancellation path.
        try {
            withContext(NonCancellable) {
                ttsModelDao.updateProgress(modelId, 0f)
                ttsModelDao.updateError(modelId, message)
            }
        } catch (e: Exception) {
            Log.e("ModelRepository", "Could not record download state for $modelId", e)
        }
    }

    /**
     * Streams [url] into [targetFile], resuming with a Range request when a partial file exists.
     *
     * [expansionRatio] is the expected uncompressed size of the payload as a multiple of the
     * downloaded size. When it is non-zero the free space for the download *and* the later
     * extraction is checked before any bytes are written, so an archive that cannot possibly fit
     * does not waste a full download first.
     */
    private suspend fun downloadFile(
        url: String,
        targetFile: File,
        expansionRatio: Float = 0f,
        onProgress: suspend (Float) -> Unit = {},
    ) {
        var downloadedBytes = if (targetFile.exists()) targetFile.length() else 0L

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", NetworkConstants.APP_USER_AGENT)
            .apply {
                if (downloadedBytes > 0) {
                    addHeader("Range", "bytes=$downloadedBytes-")
                }
            }
            .build()

        try {
            okHttpClient.newCall(request).execute().use { response ->
                if (response.code == 416) {
                    // Requested Range Not Satisfiable - might mean it's already finished
                    onProgress(1.0f)
                    return
                }

                if (!response.isSuccessful) {
                    throw NarraError.Network.ServerError(response.code, response.message)
                }

                val body = response.body
                val contentLength = body.contentLength()

                val isPartial = response.code == 206
                if (!isPartial) {
                    // Server doesn't support range or something went wrong, start from scratch
                    downloadedBytes = 0L
                }

                val totalLength = if (isPartial) downloadedBytes + contentLength else contentLength

                Log.d("ModelRepository", "Downloading $url, isPartial: $isPartial, totalLength: $totalLength")

                val remainingBytes = if (totalLength > 0) (totalLength - downloadedBytes).coerceAtLeast(0) else 0L
                val expansionBytes = (totalLength * expansionRatio).toLong()
                requireStorage(remainingBytes + expansionBytes + STORAGE_HEADROOM_BYTES, "download $url")

                val bodyStream = body.byteStream()

                FileOutputStream(targetFile, isPartial).use { outputStream ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    var lastUpdateTime = 0L

                    while (true) {
                        yield()
                        bytesRead = bodyStream.read(buffer)
                        if (bytesRead == -1) break

                        outputStream.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead

                        val currentTime = System.currentTimeMillis()
                        if (currentTime - lastUpdateTime > 500) {
                            if (totalLength > 0) {
                                val p = downloadedBytes.toFloat() / totalLength
                                onProgress(p)
                            } else {
                                onProgress(0.01f)
                            }
                            lastUpdateTime = currentTime
                        }
                    }
                    onProgress(1.0f)
                }
                Log.d("ModelRepository", "Finished downloading $url")
            }
        } catch (e: Exception) {
            Log.e("ModelRepository", "Exception during download of $url", e)
            throw e
        }
    }

    override suspend fun ensureLexiconAvailable(language: String): String? = withContext(Dispatchers.IO) {
        ensureLexiconFile(language)
    }

    /**
     * Downloads a language's forced-alignment package into `tts_models/forced_aligners/<language>/`
     * on first use.
     *
     * The archive carries one top-level directory (`english-mfa-v3.1.0/`); its contents are flattened
     * into the target so the engine can hand the directory straight to `ForcedAlignerConfig`. It is
     * extracted into a staging directory and renamed into place, so an interrupted extraction can
     * never look like an installed aligner (a missing `final.alimdl` aborts the native process).
     */
    override suspend fun ensureForcedAlignerAvailable(language: String): String? = withContext(Dispatchers.IO) {
        val directoryName = ForcedAlignerModels.directoryNameFor(language) ?: return@withContext null
        val url = ForcedAlignerModels.urlFor(language) ?: return@withContext null

        alignerMutex.withLock {
            val target = File(alignersDir, directoryName)
            if (isForcedAlignerInstalled(target)) return@withLock target.absolutePath

            if (!alignersDir.exists() && !alignersDir.mkdirs()) {
                throw IOException("Could not create aligner directory: ${alignersDir.absolutePath}")
            }

            val archive = File(alignersDir, "$directoryName.tar.bz2")
            val staging = File(alignersDir, "$directoryName$ALIGNER_STAGING_SUFFIX")
            // A cancelled extraction leaves a partial tree behind; always start from an empty stage.
            if (staging.exists() && !staging.deleteRecursively()) {
                throw IOException("Could not reset the aligner staging directory: ${staging.absolutePath}")
            }

            Log.i("ModelRepository", "Downloading forced aligner: $url")
            // The archive's own expansion is well under the models' 1.25 ratio, so reuse it to
            // reject a download that can never fit before writing any bytes.
            downloadFile(url, archive, ARCHIVE_EXPANSION_RATIO)

            try {
                extractTarBz2(archive, staging)
                if (target.exists() && !target.deleteRecursively()) {
                    throw IOException("Could not replace forced aligner: ${target.absolutePath}")
                }
                val extracted = staging.listFiles()?.singleOrNull()?.takeIf { it.isDirectory } ?: staging
                if (!extracted.renameTo(target)) {
                    throw IOException("Could not move forced aligner into place: ${target.absolutePath}")
                }
            } finally {
                // The archive is only needed for the extraction; keeping it would double the cost.
                archive.delete()
                if (staging.exists()) staging.deleteRecursively()
            }

            Log.i("ModelRepository", "Forced aligner ready: ${target.absolutePath}")
            target.absolutePath
        }
    }

    /** True when [directory] holds every file the native aligner opens. */
    private fun isForcedAlignerInstalled(directory: File): Boolean = directory.isDirectory && ForcedAlignerModels.requiredFiles.all { File(directory, it).isFile }

    /**
     * Downloads the language-scoped lexicon into [lexiconsDir] on first use. The `.part` suffix lets
     * a cancelled download resume, and the final rename keeps the engine from ever opening a
     * partially written lexicon.
     *
     * The downloaded file is the base. When the language has a [LexiconSupplement] or the user has
     * custom pronunciations, a merged copy (see [LexiconPatcher]) is returned instead so the engine
     * can pronounce the words the base lexicon lacks. The base stays on disk and is what future
     * merges start from.
     */
    private suspend fun ensureLexiconFile(
        language: String,
        onProgress: suspend (Float) -> Unit = {},
    ): String? {
        val fileName = ModelLexicons.fileNameFor(language) ?: return null
        val url = ModelLexicons.urlFor(language) ?: return null
        val target = File(lexiconsDir, fileName)

        return lexiconMutex.withLock {
            if (!target.isFile || target.length() == 0L) {
                if (!lexiconsDir.exists() && !lexiconsDir.mkdirs()) {
                    throw IOException("Could not create lexicon directory: ${lexiconsDir.absolutePath}")
                }

                val partial = File(lexiconsDir, "$fileName.part")
                Log.i("ModelRepository", "Downloading lexicon: $url")
                downloadFile(url, partial, onProgress = onProgress)

                if (target.exists() && !target.delete()) {
                    throw IOException("Could not replace lexicon: ${target.absolutePath}")
                }
                if (!partial.renameTo(target)) {
                    throw IOException("Could not move lexicon into place: ${target.absolutePath}")
                }
                Log.i("ModelRepository", "Lexicon ready: ${target.absolutePath}")
            }

            patchedLexiconPath(target, language).absolutePath
        }
    }

    /**
     * Applies the language's supplement and the user's custom pronunciations. A failure falls back
     * to the downloaded base, because both layers only add words and the base still synthesizes on
     * its own.
     */
    private suspend fun patchedLexiconPath(base: File, language: String): File {
        val supplement = LexiconSupplement.forLanguage(language)
        val overrides = customPronunciationOverrides(language)
        val revision = overrideRevision(overrides)
        return try {
            LexiconPatcher.resolve(
                base,
                supplement,
                LexiconSupplement.VERSION,
                overrides,
                revision,
            ).also { resolved ->
                if (resolved != base) Log.i("ModelRepository", "Patched lexicon ready: ${resolved.absolutePath}")
            }
        } catch (e: Exception) {
            Log.e(
                "ModelRepository",
                "Could not apply the lexicon supplement or custom pronunciations; using the base lexicon",
                e,
            )
            base
        }
    }

    /**
     * Reads the user's pronunciations for [language] as `normalized word -> IPA phones`.
     *
     * Entries that fail validation are skipped: one bad entry must not take the rest of the list (or
     * the base lexicon) down with it. A repository failure is treated the same way, so a broken
     * database still lets the engine open the base lexicon.
     */
    private suspend fun customPronunciationOverrides(language: String): Map<String, String> = try {
        val overrides = LinkedHashMap<String, String>()
        for (entry in customPronunciationRepository.snapshot(language)) {
            val key = PronunciationValidator.normalizeWord(entry.word)
            if (key == null) {
                Log.w("ModelRepository", "Skipping custom pronunciation with an unusable word: '${entry.word}'")
                continue
            }
            when (val converted = ArpabetToIpa.convert(entry.arpabet)) {
                is ArpabetToIpa.Result.Success -> overrides[key] = converted.ipa
                is ArpabetToIpa.Result.Failure -> {
                    val token = converted.token?.let { " ($it)" }.orEmpty()
                    Log.w(
                        "ModelRepository",
                        "Skipping custom pronunciation for '$key': ${converted.reason}$token",
                    )
                }
            }
        }
        overrides
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("ModelRepository", "Could not load custom pronunciations; using the base lexicon", e)
        emptyMap()
    }

    /**
     * Revision of the override set, or `""` when there are none. Including it in the marker makes
     * [LexiconPatcher] regenerate the merged file whenever the entries or the ARPAbet mapping change;
     * removing the last entry drops the revision and rebuilds the base-plus-supplement copy.
     */
    private fun overrideRevision(overrides: Map<String, String>): String {
        if (overrides.isEmpty()) return ""
        val payload = overrides.toSortedMap().entries.joinToString("\n") { (word, ipa) ->
            "$word$REVISION_SEPARATOR$ipa"
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        val hex = hash.joinToString("") { byte ->
            byte.toInt().and(0xFF).toString(16).padStart(2, '0')
        }
        return "arpabet-${ArpabetToIpa.VERSION}:${hex.take(16)}"
    }

    /**
     * Expands [archiveFile] into [targetDir], reporting progress from the compressed bytes consumed
     * so a single pass is enough (tracking entries required decompressing the archive twice).
     *
     * Each entry is checked against the free space reported by its tar header before it is written,
     * which turns a mid-write `ENOSPC` into a clean [NarraError.Storage.DiskFull].
     */
    internal suspend fun extractTarBz2(
        archiveFile: File,
        targetDir: File,
        onProgress: suspend (Float) -> Unit = {},
    ) {
        Log.i("ModelRepository", "Extracting ${archiveFile.name} to ${targetDir.absolutePath}")
        val targetCanonicalPath = targetDir.canonicalPath
        val archiveBytes = archiveFile.length().coerceAtLeast(1L)
        withContext(Dispatchers.IO) {
            FileInputStream(archiveFile).use { fis ->
                val countingStream = CountingInputStream(fis)
                // Buffered: bzip2 pulls one byte at a time, and the counter stays underneath so
                // progress is still reported from compressed bytes consumed.
                BufferedInputStream(countingStream, STREAM_BUFFER_BYTES).use { buffered ->
                    BZip2CompressorInputStream(buffered).use { bzis ->
                        TarArchiveInputStream(bzis).use { tais ->
                            val buffer = ByteArray(STREAM_BUFFER_BYTES)
                            var entry = tais.nextEntry
                            var lastReportedProgress = 0f
                            var skippedEntries = 0
                            while (entry != null) {
                                yield()
                                val curFile = File(targetDir, entry.name)

                                // Path traversal validation (Tar Slip protection)
                                if (!curFile.canonicalPath.startsWith(targetCanonicalPath + File.separator)) {
                                    throw SecurityException("Malicious zip entry: ${entry.name}")
                                }

                                if (!entry.isDirectory) {
                                    if (entry.name.contains(UNUSED_ARCHIVE_SEGMENT)) {
                                        // Consume the bytes so the tar stays aligned, but write nothing.
                                        discardEntryData(tais, entry.size, buffer)
                                        skippedEntries++
                                    } else {
                                        requireStorage(
                                            entry.size.coerceAtLeast(0L) + STORAGE_HEADROOM_BYTES,
                                            "extract ${entry.name}",
                                        )
                                        curFile.parentFile?.mkdirs()
                                        FileOutputStream(curFile).use { fos ->
                                            // Custom copyTo with yield for cancellation
                                            var bytesRead: Int
                                            while (tais.read(buffer).also { bytesRead = it } != -1) {
                                                yield()
                                                fos.write(buffer, 0, bytesRead)
                                            }
                                        }
                                    }
                                }

                                entry = tais.nextEntry
                                val progress = (countingStream.bytesRead.toFloat() / archiveBytes).coerceIn(0f, 1f)
                                if (progress - lastReportedProgress >= EXTRACTION_PROGRESS_STEP) {
                                    lastReportedProgress = progress
                                    onProgress(progress)
                                }
                            }
                            if (skippedEntries > 0) {
                                Log.i(
                                    "ModelRepository",
                                    "Skipped $skippedEntries unused $UNUSED_ARCHIVE_SEGMENT entries",
                                )
                            }
                        }
                    }
                }
            }
        }
        onProgress(1f)
    }

    /**
     * Reads and drops an entry's payload so [TarArchiveInputStream] stays aligned with the next
     * entry. The bzip2 stream is sequential, so the bytes still decompress; only the disk write and
     * the resulting file are avoided.
     */
    private suspend fun discardEntryData(
        tais: TarArchiveInputStream,
        size: Long,
        buffer: ByteArray,
    ) {
        var remaining = size
        while (remaining > 0) {
            val read = tais.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read == -1) return
            remaining -= read
            yield()
        }
    }

    /**
     * Fails before a write that cannot fit rather than letting the kernel return `ENOSPC` halfway
     * through a download or a large model file. [STORAGE_HEADROOM_BYTES] stays free so progress and
     * the error message can still be persisted.
     */
    private fun requireStorage(requiredBytes: Long, operation: String) {
        if (requiredBytes <= 0) return
        val availableBytes = availableStorageBytes()
        if (availableBytes >= requiredBytes) return
        Log.e(
            "ModelRepository",
            "Not enough storage for $operation: required=$requiredBytes available=$availableBytes",
        )
        throw NarraError.Storage.DiskFull(
            context.getString(
                R.string.settings_voices_error_storage,
                Formatter.formatShortFileSize(context, requiredBytes),
                Formatter.formatShortFileSize(context, availableBytes),
            ),
        )
    }

    /**
     * Bytes the models directory can grow into.
     *
     * Deliberately [File.usableSpace] rather than `StorageManager.getAllocatableBytes()`:
     * allocatable subtracts the volume's low-storage warning reserve (~260 MB on a 6 GB volume), so
     * it reported 8 MB free while the filesystem still had ~268 MB and aborted valid installs. A
     * write needs real free space; [STORAGE_HEADROOM_BYTES] keeps a little in reserve.
     */
    @Suppress("UsableSpace") // getAllocatableBytes() subtracts the low-storage threshold; see above.
    private fun availableStorageBytes(): Long = modelsDir.usableSpace

    private fun findAndMoveModelFiles(targetDir: File) {
        val rootSubDirs = targetDir.listFiles { file -> file.isDirectory } ?: return

        // Find the top-level directory in the archive (e.g. vits-piper-en_US-amy-low/)
        // Move EVERYTHING inside it up to targetDir
        for (subDir in rootSubDirs) {
            if (subDir.name.contains("vits-") || subDir.name.contains("kokoro-") || subDir.name.contains("matcha-")) {
                subDir.listFiles()?.forEach { file ->
                    val dest = File(targetDir, file.name)
                    if (dest.exists()) dest.deleteRecursively()
                    file.renameTo(dest)
                }
                subDir.deleteRecursively()
            }
        }

        // Ensure main model file is named model.onnx
        val allFiles = targetDir.listFiles() ?: return
        val onnxFile = allFiles.find { it.name.endsWith(".onnx") && it.name != "model.onnx" }
        onnxFile?.renameTo(File(targetDir, "model.onnx"))
    }

    override suspend fun deleteModel(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            // Read the row first: the language selects the shared aligner and lexicon that may need
            // reclaiming once this is the last model that uses it.
            val model = ttsModelDao.getModelById(modelId)
            val targetDir = File(modelsDir, modelId)
            if (targetDir.exists()) {
                targetDir.deleteRecursively()
            }
            ttsModelDao.updateDownloadStatus(modelId, false, null)
            ttsModelDao.updateProgress(modelId, 0f)
            model?.language?.let { language -> reclaimUnusedLanguageAssets(modelId, language) }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(NarraError.Unknown(e))
        }
    }

    /**
     * Deletes the language's forced aligner (~47–60 MB) and lexicon (~6 MB plus its derived copies)
     * when no other downloaded model still needs them. Both are shared per language and are the
     * largest files outside the model directories, so leaving them behind would keep the space
     * forever. A cleanup failure never fails the delete: the model itself is already gone.
     */
    private suspend fun reclaimUnusedLanguageAssets(
        modelId: String,
        language: String,
    ) {
        try {
            val subtag = ModelLexicons.primarySubtag(language)
            val stillUsed = ttsModelDao.getAllModels().first().any { other ->
                other.id != modelId &&
                    other.isDownloaded &&
                    ModelLexicons.primarySubtag(other.language) == subtag
            }
            if (stillUsed) return

            val reclaimed = StringBuilder()
            var reclaimedBytes = 0L

            fun reclaim(file: File) {
                if (!file.exists()) return
                val bytes = sizeOf(file)
                if (!file.deleteRecursively()) {
                    Log.w("ModelRepository", "Could not delete unused shared asset: ${file.absolutePath}")
                    return
                }
                reclaimedBytes += bytes
                if (reclaimed.isNotEmpty()) reclaimed.append(", ")
                reclaimed.append("${file.name} (${bytes / 1024} KB)")
            }

            ForcedAlignerModels.directoryNameFor(language)?.let { directoryName ->
                reclaim(File(alignersDir, directoryName))
                reclaim(File(alignersDir, "$directoryName.tar.bz2"))
                reclaim(File(alignersDir, "$directoryName$ALIGNER_STAGING_SUFFIX"))
            }
            ModelLexicons.fileNameFor(language)?.let { fileName ->
                val base = File(lexiconsDir, fileName)
                reclaim(File(lexiconsDir, "$fileName.part"))
                reclaim(base)
                val merged = LexiconPatcher.mergedFileFor(base)
                reclaim(File(lexiconsDir, merged.name + ".part"))
                reclaim(merged)
            }

            if (reclaimed.isNotEmpty()) {
                Log.i(
                    "ModelRepository",
                    "Reclaimed $reclaimedBytes bytes of shared $subtag assets: $reclaimed",
                )
            }
        } catch (e: Exception) {
            Log.e("ModelRepository", "Could not reclaim shared assets for $language", e)
        }
    }

    /** Size a file, or a directory tree, so a cleanup can report what it freed. */
    private fun sizeOf(file: File): Long = if (file.isFile) {
        file.length()
    } else {
        file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    override suspend fun getModelPath(modelId: String): String? = withContext(Dispatchers.IO) {
        val targetDir = File(modelsDir, modelId)
        if (targetDir.exists()) targetDir.absolutePath else null
    }
}

/**
 * Counts bytes pulled from the compressed archive so extraction progress can be reported without
 * decompressing the whole archive once just to size the work.
 */
private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var bytesRead: Long = 0
        private set

    override fun read(): Int = super.read().also { if (it != -1) bytesRead++ }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int = super.read(buffer, offset, length).also { if (it > 0) bytesRead += it }
}

/**
 * Best-effort detection of a full volume for failures that escaped [ModelRepositoryImpl]'s
 * free-space checks, for example when another process fills the disk in between. Structured checks
 * run first; the message/class-name fallbacks exist because the framework throws several unrelated
 * exception types (`ENOSPC`, SQLCipher's `SQLiteFullException`) for the same condition.
 */
internal fun Throwable.isDiskFull(): Boolean {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 8) {
        if (current is NarraError.Storage.DiskFull) return true
        if (current.javaClass.simpleName == "SQLiteFullException") return true
        if (current.message?.contains("ENOSPC", ignoreCase = true) == true) return true
        current = current.cause
        depth++
    }
    return false
}
