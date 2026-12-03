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
package com.mienaiknife.narra.tts.ondevice

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Covers the two load-time optimizations in [LexiconIndex.load]: the ASCII fast path must build the
 * same keys as the NFC path, and the single-entry cache must be reused only while the file is
 * unchanged.
 */
class LexiconIndexLoadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        LexiconIndex.clearCacheForTest()
    }

    @After
    fun tearDown() {
        LexiconIndex.clearCacheForTest()
    }

    @Test
    fun `ascii keys are trimmed and lowercased like the unicode path`() {
        val raw = "  HellO  "
        val file = lexiconFile("$raw || h ə lˈ oʊ")

        val index = LexiconIndex.load(file)

        // The same transform the NFC path applies to a non-ASCII key.
        val expectedKey = Normalizer.normalize(
            Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT),
            Normalizer.Form.NFC,
        )
        assertTrue(index.isKnown(expectedKey))
        assertTrue(index.isKnown("hello"))
        assertTrue(index.isKnown("HELLO"))
    }

    @Test
    fun `ascii keys keep the punctuation the lexicon stores`() {
        // The native loader keys contractions and possessives with the ASCII apostrophe; the
        // lookup strips only *leading and trailing* non-word characters, so an internal mark must
        // survive the ASCII fast path unchanged.
        val index = LexiconIndex.load(lexiconFile("don't || d oʊ n t"))

        assertTrue(index.isKnown("don't"))
        assertTrue(index.isKnown("  DON'T  "))
    }

    @Test
    fun `non ascii keys still match either unicode form`() {
        val file = lexiconFile(Normalizer.normalize("café", Normalizer.Form.NFD) + " || k ə fˈ eɪ")

        val index = LexiconIndex.load(file)

        assertTrue(index.isKnown("café"))
        assertTrue(index.isKnown("CAFÉ"))
        assertTrue(index.isKnown(Normalizer.normalize("café", Normalizer.Form.NFD)))
    }

    @Test
    fun `an unchanged file is only indexed once`() {
        val file = lexiconFile("hello || h ə lˈ oʊ")

        val first = LexiconIndex.load(file)

        assertSame(first, LexiconIndex.load(file))
    }

    @Test
    fun `a regenerated file is reloaded`() {
        val file = lexiconFile("hello || h ə lˈ oʊ")
        val first = LexiconIndex.load(file)

        file.writeText("hello || h ə lˈ oʊ\nworld || w ˈɜː l d\n")
        // A regenerated lexicon can land within the same millisecond; make the metadata change
        // explicit so the test does not depend on the filesystem's timestamp resolution.
        file.setLastModified(System.currentTimeMillis() + TIMESTAMP_STEP_MS)

        val second = LexiconIndex.load(file)

        assertNotSame(first, second)
        assertTrue(second.isKnown("hello"))
        assertTrue(second.isKnown("world"))
    }

    @Test
    fun `a same-size rewrite is reloaded when the modified time changes`() {
        val file = lexiconFile("apple || ˈæ p əl")
        val first = LexiconIndex.load(file)

        file.writeText("tango || tˈ æ ŋ g oʊ")
        file.setLastModified(System.currentTimeMillis() + TIMESTAMP_STEP_MS)

        val second = LexiconIndex.load(file)

        assertNotSame(first, second)
        assertTrue(second.isKnown("tango"))
        assertFalse(second.isKnown("apple"))
    }

    @Test
    fun `different files are indexed independently`() {
        val first = LexiconIndex.load(lexiconFile("hello || h ə lˈ oʊ"))
        val second = LexiconIndex.load(lexiconFile("world || w ˈɜː l d"))

        assertTrue(first.isKnown("hello"))
        assertFalse(first.isKnown("world"))
        assertTrue(second.isKnown("world"))
        assertFalse(second.isKnown("hello"))
    }

    @Test
    fun `clearing the cache forces a fresh index`() {
        val file = lexiconFile("hello || h ə lˈ oʊ")
        val first = LexiconIndex.load(file)

        LexiconIndex.clearCacheForTest()

        assertNotSame(first, LexiconIndex.load(file))
    }

    private fun lexiconFile(vararg lines: String): File {
        val file = tempFolder.newFile()
        file.writeText(lines.joinToString("\n"))
        return file
    }

    private companion object {
        const val TIMESTAMP_STEP_MS = 5_000L
    }
}
