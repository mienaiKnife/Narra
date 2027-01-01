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
import androidx.work.WorkManager
import com.mienaiknife.narra.data.local.dao.TtsModelDao
import com.mienaiknife.narra.domain.NarraError
import com.mienaiknife.narra.domain.models.CustomPronunciation
import com.mienaiknife.narra.domain.models.PronunciationNotation
import com.mienaiknife.narra.domain.repository.CustomPronunciationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class ModelRepositorySecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var repository: ModelRepositoryImpl
    private lateinit var dao: TtsModelDao
    private lateinit var workManager: WorkManager
    private lateinit var targetDir: File
    private lateinit var filesDir: File
    private val pronunciations = FakeCustomPronunciationRepository()

    @Before
    fun setUp() {
        val mockContext = mock(Context::class.java)
        dao = mock(TtsModelDao::class.java)
        val mockClient = mock(OkHttpClient::class.java)
        workManager = mock(WorkManager::class.java)

        filesDir = tempFolder.newFolder("files")
        `when`(mockContext.filesDir).thenReturn(filesDir)

        repository = ModelRepositoryImpl(mockContext, dao, mockClient, workManager, pronunciations)
        targetDir = tempFolder.newFolder("target")
    }

    @Test
    fun `ensureLexiconAvailable returns null for a language without a lexicon`() = runBlocking {
        assertNull(repository.ensureLexiconAvailable("fr"))
    }

    @Test
    fun `ensureForcedAlignerAvailable returns null for a language without an aligner`() = runBlocking {
        assertNull(repository.ensureForcedAlignerAvailable("fr"))
    }

    @Test
    fun `ensureForcedAlignerAvailable reuses an installed package without downloading`() = runBlocking {
        val alignerDir = File(filesDir, "tts_models/forced_aligners/en")
        alignerDir.mkdirs()
        ForcedAlignerModels.requiredFiles.forEach { File(alignerDir, it).writeText("stub") }

        // The mocked OkHttpClient would fail the test if the repository tried to download anything.
        val path = requireNotNull(repository.ensureForcedAlignerAvailable("en-US"))

        assertEquals(alignerDir.absolutePath, path)
    }

    @Test
    fun `an incomplete aligner install is not reused`() = runBlocking {
        val alignerDir = File(filesDir, "tts_models/forced_aligners/en")
        alignerDir.mkdirs()
        // A partial extraction must never be handed to the native aligner, which aborts on a
        // missing final.alimdl.
        File(alignerDir, "tree").writeText("stub")

        // The download fails against the mocked client, so the call reports the language as
        // unusable instead of returning the half-extracted directory.
        assertNull(runCatching { repository.ensureForcedAlignerAvailable("en") }.getOrNull())
    }

    @Test
    fun `ensureLexiconAvailable reuses an already downloaded lexicon and merges the supplement`() = runBlocking {
        val lexicon = File(filesDir, "tts_models/lexicons/lexicon-en-us.txt")
        lexicon.parentFile?.mkdirs()
        lexicon.writeText("hello || h ə lˈ o ʊ\n")

        val path = requireNotNull(repository.ensureLexiconAvailable("en-US"))

        val merged = File(path)
        assertTrue(merged.isFile)
        assertEquals("lexicon-en-us.narra.txt", merged.name)
        assertTrue(merged.readText().contains("hello || h ə lˈ o ʊ"))
        assertTrue(merged.readText().contains("seem || sˈ iː m"))

        // The downloaded base is recoverable and untouched.
        assertTrue(lexicon.isFile)
        assertEquals("hello || h ə lˈ o ʊ\n", lexicon.readText())
    }

    @Test
    fun `custom pronunciations are appended last so they override the base lexicon`() = runBlocking {
        val lexicon = File(filesDir, "tts_models/lexicons/lexicon-en-us.txt")
        lexicon.parentFile?.mkdirs()
        lexicon.writeText("hello || h ə lˈ o ʊ\n")

        pronunciations.entries = listOf(
            CustomPronunciation(
                word = "Hello",
                input = "HH AH0 L OW1",
                notation = PronunciationNotation.ARPABET,
                ipa = "h ə l ˈ o ʊ",
            ),
            CustomPronunciation(
                word = "Narra",
                input = "N AA1 R AH0",
                notation = PronunciationNotation.ARPABET,
                ipa = "n ˈ ɑː ɹ ə",
            ),
        )

        val merged = File(requireNotNull(repository.ensureLexiconAvailable("en-US")))
        val lines = merged.readLines()

        val baseLine = "hello || h ə lˈ o ʊ"
        val overriddenHello = "hello || h ə l ˈ o ʊ"
        val newWord = "narra || n ˈ ɑː ɹ ə"

        assertTrue("the base line must be kept", lines.contains(baseLine))
        assertTrue("the user line must follow the base line", lines.indexOf(overriddenHello) > lines.indexOf(baseLine))
        assertTrue("a user word absent from the base must be appended", lines.contains(newWord))
        // Sherpa-ONNX 2.0.4 keeps the last duplicate key, so appended user entries win.
        assertEquals(newWord, lines.last())
        assertTrue(
            "the revision must be recorded in the marker",
            lines.first().startsWith("# Narra lexicon supplement v${LexiconSupplement.VERSION} pronunciation-"),
        )
    }

    @Test
    fun `removing the last custom pronunciation regenerates the base plus supplement`() = runBlocking {
        val lexicon = File(filesDir, "tts_models/lexicons/lexicon-en-us.txt")
        lexicon.parentFile?.mkdirs()
        lexicon.writeText("hello || h ə lˈ o ʊ\n")

        pronunciations.entries = listOf(
            CustomPronunciation(
                word = "Narra",
                input = "N AA1 R AH0",
                notation = PronunciationNotation.ARPABET,
                ipa = "n ˈ ɑː ɹ ə",
            ),
        )
        val withOverride = File(requireNotNull(repository.ensureLexiconAvailable("en-US")))
        assertTrue(withOverride.readText().contains("narra || n ˈ ɑː ɹ ə"))

        pronunciations.entries = emptyList()
        val merged = File(requireNotNull(repository.ensureLexiconAvailable("en-US")))
        val lines = merged.readLines()

        assertEquals("# Narra lexicon supplement v${LexiconSupplement.VERSION}", lines.first())
        assertFalse(lines.any { it.startsWith("narra ||") })
        assertTrue("the built-in supplement must still be merged", lines.contains("seem || sˈ iː m"))
    }

    @Test
    fun `extractTarBz2 throws SecurityException on path traversal`() {
        val archiveFile = tempFolder.newFile("malicious.tar.bz2")

        // Create a malicious tar.bz2 with a ../ entry
        FileOutputStream(archiveFile).use { fos ->
            BZip2CompressorOutputStream(fos).use { bzos ->
                TarArchiveOutputStream(bzos).use { tos ->
                    // Use a path that would go outside the target directory
                    val entry = TarArchiveEntry("../outside.txt")
                    val content = "malicious content".toByteArray()
                    entry.size = content.size.toLong()
                    tos.putArchiveEntry(entry)
                    tos.write(content)
                    tos.closeArchiveEntry()
                }
            }
        }

        assertThrows(SecurityException::class.java) {
            runBlocking {
                repository.extractTarBz2(archiveFile, targetDir)
            }
        }
    }

    @Test
    fun `extractTarBz2 succeeds on valid entries`() = runBlocking {
        val archiveFile = tempFolder.newFile("valid.tar.bz2")

        FileOutputStream(archiveFile).use { fos ->
            BZip2CompressorOutputStream(fos).use { bzos ->
                TarArchiveOutputStream(bzos).use { tos ->
                    val entry = TarArchiveEntry("model.onnx")
                    val content = "model content".toByteArray()
                    entry.size = content.size.toLong()
                    tos.putArchiveEntry(entry)
                    tos.write(content)
                    tos.closeArchiveEntry()
                }
            }
        }

        repository.extractTarBz2(archiveFile, targetDir)

        val extractedFile = File(targetDir, "model.onnx")
        org.junit.Assert.assertTrue(extractedFile.exists())
        org.junit.Assert.assertEquals("model content", extractedFile.readText())
    }

    @Test
    fun `extractTarBz2 reports progress in order and finishes at 100 percent`() = runBlocking {
        val archiveFile = tempFolder.newFile("progress.tar.bz2")

        FileOutputStream(archiveFile).use { fos ->
            BZip2CompressorOutputStream(fos).use { bzos ->
                TarArchiveOutputStream(bzos).use { tos ->
                    for (name in listOf("first.onnx", "second.onnx")) {
                        val content = ByteArray(64 * 1024) { it.toByte() }
                        val entry = TarArchiveEntry(name)
                        entry.size = content.size.toLong()
                        tos.putArchiveEntry(entry)
                        tos.write(content)
                        tos.closeArchiveEntry()
                    }
                }
            }
        }

        val reported = mutableListOf<Float>()
        repository.extractTarBz2(archiveFile, targetDir) { reported += it }

        assertTrue("progress must be reported", reported.isNotEmpty())
        assertEquals(1f, reported.last(), 0f)
        assertTrue(
            "progress must never move backwards",
            reported.zipWithNext().all { (previous, next) -> next >= previous },
        )
        assertEquals(64 * 1024, File(targetDir, "second.onnx").length().toInt())
    }

    @Test
    fun `extractTarBz2 skips the unused espeak-ng-data tree`() = runBlocking {
        val archiveFile = tempFolder.newFile("bundle.tar.bz2")

        FileOutputStream(archiveFile).use { fos ->
            BZip2CompressorOutputStream(fos).use { bzos ->
                TarArchiveOutputStream(bzos).use { tos ->
                    val entries = mapOf(
                        "bundle/model.onnx" to "model content".toByteArray(),
                        "bundle/espeak-ng-data/en_dict" to ByteArray(4096) { it.toByte() },
                    )
                    for ((name, content) in entries) {
                        val entry = TarArchiveEntry(name)
                        entry.size = content.size.toLong()
                        tos.putArchiveEntry(entry)
                        tos.write(content)
                        tos.closeArchiveEntry()
                    }
                }
            }
        }

        val reported = mutableListOf<Float>()
        repository.extractTarBz2(archiveFile, targetDir) { reported += it }

        assertEquals("model content", File(targetDir, "bundle/model.onnx").readText())
        assertFalse(File(targetDir, "bundle/espeak-ng-data/en_dict").exists())
        assertEquals(1f, reported.last(), 0f)
    }

    @Test
    fun `cancelDownload cancels the worker and resets the row`() = runBlocking {
        repository.cancelDownload("kokoro-en-v0_19")

        verify(workManager).cancelUniqueWork("download_kokoro-en-v0_19")
        verify(dao).updateProgress("kokoro-en-v0_19", 0f)
        verify(dao).updateError("kokoro-en-v0_19", null)
    }

    @Test
    fun `isDiskFull recognises space exhaustion through the cause chain`() {
        assertTrue(NarraError.Storage.DiskFull("full").isDiskFull())
        assertTrue(IOException("write failed: ENOSPC (No space left on device)").isDiskFull())
        assertTrue(RuntimeException("wrapped", IOException("ENOSPC")).isDiskFull())
        assertFalse(IOException("connection reset by peer").isDiskFull())
    }

    private class FakeCustomPronunciationRepository(
        var entries: List<CustomPronunciation> = emptyList(),
    ) : CustomPronunciationRepository {
        override fun observeAll(): Flow<List<CustomPronunciation>> = flowOf(entries)

        override suspend fun snapshot(language: String): List<CustomPronunciation> = entries

        override suspend fun upsert(entry: CustomPronunciation): Result<Unit> = Result.success(Unit)

        override suspend fun replace(
            previous: CustomPronunciation,
            replacement: CustomPronunciation,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun delete(entry: CustomPronunciation): Result<Unit> = Result.success(Unit)
    }
}
