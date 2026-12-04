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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class LexiconPronunciationsTest {
    @Before
    fun clearCache() {
        LexiconPronunciations.clearCacheForTest()
    }

    @After
    fun clearCacheAfter() {
        LexiconPronunciations.clearCacheForTest()
    }

    @Test
    fun `last duplicate wins`() {
        withLexicon(
            """
            hello || h ə l ˈ o ʊ
            hello || h ˈ ɛ l o ʊ
            """.trimIndent(),
        ) { pronunciations ->
            assertEquals("h ˈ ɛ l o ʊ", pronunciations.singleWordPhones("HELLO"))
        }
    }

    @Test
    fun `phrases are looked up as a sequence and keep the last entry`() {
        withLexicon(
            """
            baton || b æ t ˈ ɑ n
            baton rouge || b æ t ɑ n ɹ ˈ u ʒ
            baton rouge || b æ t ɑ n ɹ ˈ u ʒ ə
            """.trimIndent(),
        ) { pronunciations ->
            assertEquals("b æ t ɑ n ɹ ˈ u ʒ ə", pronunciations.phrasePhones(listOf("Baton", "Rouge")))
            assertEquals(2, pronunciations.maxPhraseWords)
        }
    }

    @Test
    fun `unknown and phrase keys are not single word phones`() {
        withLexicon(
            """
            baton rouge || b æ t ɑ n ɹ ˈ u ʒ
            """.trimIndent(),
        ) { pronunciations ->
            assertNull(pronunciations.singleWordPhones("baton"))
            assertNull(pronunciations.singleWordPhones("missing"))
            assertNull(pronunciations.phrasePhones(listOf("baton")))
        }
    }

    @Test
    fun `comments and blank lines are ignored`() {
        withLexicon(
            """
            # Narra lexicon supplement v1
            hello || h ə l ˈ o ʊ

            """.trimIndent(),
        ) { pronunciations ->
            assertEquals("h ə l ˈ o ʊ", pronunciations.singleWordPhones("hello"))
        }
    }

    @Test(expected = IOException::class)
    fun `missing file fails loudly`() {
        val missing = File.createTempFile("missing-lexicon", ".txt").apply { delete() }
        LexiconPronunciations.load(missing)
    }

    @Test
    fun `known keys can be supplied by the membership index`() {
        val file = File.createTempFile("lexicon-pronunciations", ".txt")
        try {
            file.writeText("hello || h ə l ˈ o ʊ")
            val index = LexiconIndex.load(file)
            val pronunciations = LexiconPronunciations.load(file, index.singleWordHashes())
            assertEquals("h ə l ˈ o ʊ", pronunciations.singleWordPhones("hello"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `unicode phones round trip`() {
        withLexicon("café || k ˈ æ f e ɪ") { pronunciations ->
            assertTrue(pronunciations.singleWordPhones("café") == "k ˈ æ f e ɪ")
        }
    }

    private fun withLexicon(content: String, block: (LexiconPronunciations) -> Unit) {
        val file = File.createTempFile("lexicon-pronunciations", ".txt")
        try {
            file.writeText(content)
            block(LexiconPronunciations.load(file))
        } finally {
            file.delete()
        }
    }
}
