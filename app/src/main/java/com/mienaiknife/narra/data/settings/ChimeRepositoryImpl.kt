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
package com.mienaiknife.narra.data.settings

import android.content.Context
import com.mienaiknife.narra.domain.repository.ChimeImportResult
import com.mienaiknife.narra.domain.repository.ChimeRejection
import com.mienaiknife.narra.domain.repository.ChimeRepository
import com.mienaiknife.narra.utils.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps a single user-supplied chime in `filesDir/chimes/chime.<ext>`.
 *
 * The file is streamed into a temporary name with a hard byte limit, validated, and only then
 * swapped in, so a rejected import leaves the previous chime untouched. The extension is part of
 * the stored name so a later import of a different container replaces the old file instead of
 * leaving two candidates behind.
 */
@Singleton
class ChimeRepositoryImpl
@Inject
constructor(
    @param:ApplicationContext private val context: Context,
    private val probe: ChimeProbe,
) : ChimeRepository {

    private val chimeDirectory: File
        get() = File(context.filesDir, DIRECTORY_NAME)

    override suspend fun customChimeFile(): File? = withContext(Dispatchers.IO) {
        chimeDirectory.listFiles()
            ?.firstOrNull { it.isFile && it.name.startsWith("$FILE_PREFIX.") && it.length() > 0L }
    }

    override suspend fun importChime(
        displayName: String,
        input: InputStream,
    ): ChimeImportResult = withContext(Dispatchers.IO) {
        val extension = supportedExtension(displayName)
            ?: return@withContext ChimeImportResult.Rejected(ChimeRejection.UNSUPPORTED_FORMAT)

        val directory = chimeDirectory
        if (!directory.exists() && !directory.mkdirs()) {
            Log.e(TAG, "Could not create the chime directory at ${directory.absolutePath}")
            return@withContext ChimeImportResult.Rejected(ChimeRejection.UNREADABLE)
        }

        val temporary = File(directory, TEMP_NAME)
        try {
            if (!copyWithLimit(input, temporary)) {
                return@withContext ChimeImportResult.Rejected(ChimeRejection.TOO_LARGE)
            }
            if (temporary.length() == 0L) {
                return@withContext ChimeImportResult.Rejected(ChimeRejection.UNREADABLE)
            }

            val duration = probe.durationMs(temporary)
                ?: return@withContext ChimeImportResult.Rejected(ChimeRejection.UNREADABLE)
            if (duration > ChimeRepository.MAX_DURATION_MS) {
                return@withContext ChimeImportResult.Rejected(ChimeRejection.TOO_LONG)
            }

            val target = File(directory, "$FILE_PREFIX.$extension")
            if (!temporary.renameTo(target)) {
                temporary.copyTo(target, overwrite = true)
            }
            // Only drop the previous chime once the replacement is in place, so a failed move
            // cannot leave the user with no custom chime at all.
            deleteStoredChime(keep = target)
            ChimeImportResult.Success(duration)
        } catch (e: IOException) {
            Log.e(TAG, "Could not store the custom chime", e)
            ChimeImportResult.Rejected(ChimeRejection.UNREADABLE)
        } catch (e: SecurityException) {
            Log.e(TAG, "Could not read the chosen chime", e)
            ChimeImportResult.Rejected(ChimeRejection.UNREADABLE)
        } finally {
            if (temporary.exists() && !temporary.delete()) {
                Log.e(TAG, "Could not remove the temporary chime file")
            }
        }
    }

    override suspend fun clearCustomChime() {
        withContext(Dispatchers.IO) { deleteStoredChime() }
    }

    /** Copies at most [ChimeRepository.MAX_SIZE_BYTES], returning `false` when the input is longer. */
    private fun copyWithLimit(input: InputStream, target: File): Boolean {
        var total = 0L
        var exceeded = false
        target.outputStream().use { output ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (!exceeded) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > ChimeRepository.MAX_SIZE_BYTES) {
                    exceeded = true
                } else {
                    output.write(buffer, 0, read)
                }
            }
        }
        if (exceeded) target.delete()
        return !exceeded
    }

    private fun deleteStoredChime(keep: File? = null) {
        chimeDirectory.listFiles()
            ?.filter { it.name.startsWith("$FILE_PREFIX.") && it != keep }
            ?.forEach { file ->
                if (!file.delete()) Log.e(TAG, "Could not delete ${file.name}")
            }
    }

    private fun supportedExtension(displayName: String): String? {
        val extension = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return extension.takeIf { it in SUPPORTED_EXTENSIONS }
    }

    private companion object {
        const val TAG = "ChimeRepository"
        const val DIRECTORY_NAME = "chimes"
        const val FILE_PREFIX = "chime"
        const val TEMP_NAME = ".chime-upload.tmp"
        const val BUFFER_SIZE = 8 * 1024

        /** Containers Android's media stack decodes on every supported API level. */
        val SUPPORTED_EXTENSIONS = setOf("mp3", "ogg", "oga", "opus", "wav", "m4a", "aac", "flac")
    }
}
