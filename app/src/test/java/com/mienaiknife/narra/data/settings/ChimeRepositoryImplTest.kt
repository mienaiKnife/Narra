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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mienaiknife.narra.domain.repository.ChimeImportResult
import com.mienaiknife.narra.domain.repository.ChimeRejection
import com.mienaiknife.narra.domain.repository.ChimeRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class ChimeRepositoryImplTest {
    private lateinit var context: Context
    private lateinit var repository: ChimeRepositoryImpl
    private lateinit var probe: FakeChimeProbe

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "chimes").deleteRecursively()
        probe = FakeChimeProbe(durationMs = 900L)
        repository = ChimeRepositoryImpl(context, probe)
    }

    @Test
    fun `custom chime is absent before any import`() = runTest {
        assertNull(repository.customChimeFile())
    }

    @Test
    fun `import stores a supported file under the chime directory`() = runTest {
        val result = repository.importChime("bell.mp3", ByteArrayInputStream(byteArrayOf(1, 2, 3)))

        assertEquals(ChimeImportResult.Success(900L), result)
        val stored = repository.customChimeFile()
        assertNotNull(stored)
        assertEquals("chime.mp3", stored?.name)
        assertEquals(listOf<Byte>(1, 2, 3), stored?.readBytes()?.toList())
    }

    @Test
    fun `import rejects an unsupported extension without probing the file`() = runTest {
        val result = repository.importChime("notes.txt", ByteArrayInputStream(byteArrayOf(1)))

        assertEquals(ChimeImportResult.Rejected(ChimeRejection.UNSUPPORTED_FORMAT), result)
        assertEquals(0, probe.calls)
    }

    @Test
    fun `import rejects a file larger than the size limit`() = runTest {
        val oversized = ByteArray((ChimeRepository.MAX_SIZE_BYTES + 1).toInt())

        val result = repository.importChime("huge.wav", ByteArrayInputStream(oversized))

        assertEquals(ChimeImportResult.Rejected(ChimeRejection.TOO_LARGE), result)
        assertNull(repository.customChimeFile())
    }

    @Test
    fun `import rejects audio longer than the duration limit`() = runTest {
        probe.durationMs = ChimeRepository.MAX_DURATION_MS + 1

        val result = repository.importChime("long.ogg", ByteArrayInputStream(byteArrayOf(1)))

        assertEquals(ChimeImportResult.Rejected(ChimeRejection.TOO_LONG), result)
        assertNull(repository.customChimeFile())
    }

    @Test
    fun `import rejects a file that cannot be decoded`() = runTest {
        probe.durationMs = null

        val result = repository.importChime("broken.flac", ByteArrayInputStream(byteArrayOf(1)))

        assertEquals(ChimeImportResult.Rejected(ChimeRejection.UNREADABLE), result)
        assertNull(repository.customChimeFile())
    }

    @Test
    fun `a rejected import leaves the previous chime in place`() = runTest {
        repository.importChime("bell.mp3", ByteArrayInputStream(byteArrayOf(7, 8, 9)))
        probe.durationMs = null

        val result = repository.importChime("broken.mp3", ByteArrayInputStream(byteArrayOf(1)))

        assertEquals(ChimeImportResult.Rejected(ChimeRejection.UNREADABLE), result)
        assertEquals(listOf<Byte>(7, 8, 9), repository.customChimeFile()?.readBytes()?.toList())
    }

    @Test
    fun `a new import replaces a chime with a different extension`() = runTest {
        repository.importChime("first.mp3", ByteArrayInputStream(byteArrayOf(1)))

        repository.importChime("second.wav", ByteArrayInputStream(byteArrayOf(2)))

        val stored = repository.customChimeFile()
        assertEquals("chime.wav", stored?.name)
        assertEquals(listOf<Byte>(2), stored?.readBytes()?.toList())
    }

    @Test
    fun `clear deletes the stored chime`() = runTest {
        repository.importChime("bell.mp3", ByteArrayInputStream(byteArrayOf(1)))

        repository.clearCustomChime()

        assertNull(repository.customChimeFile())
        assertTrue(File(context.filesDir, "chimes/chime.mp3").exists().not())
    }

    private class FakeChimeProbe(var durationMs: Long?) : ChimeProbe {
        var calls = 0

        override suspend fun durationMs(file: File): Long? {
            calls++
            return durationMs
        }
    }
}
