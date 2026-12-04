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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File

class PhonemePlannerTest {
    private lateinit var lexiconFile: File

    private val index = LexiconIndex.fromWords(
        singleWords = listOf(
            "hello", "world", "controller", "controllers", "car", "like", "multi", "modal", "l", "m",
            "api", "box", "it's", "g", "p", "u", "s", "n", "us", "un", "nasa",
            "open", "code", "knife",
        ),
        phraseWords = listOf("baton", "rouge"),
    )

    private val inventory = ModelPhoneInventory.fromSymbols(
        listOf(
            "h", "ə", "l", "ˈ", "o", "ʊ", "w", "ɜː", "d", "b", "æ", "t", "ɑ", "ɑː", "n",
            "ɹ", "u", "ʒ", "k", "m", "ɛ", "z", "ɪ", "s", "f", "θ", "p", "ɡ", "r", "a",
            "ʌ", "i", "ˌ", "ː", "ɚ",
        ),
    )

    private val g2p = object : GraphemeToPhoneme {
        override fun phonemize(word: String): String? = when (word) {
            "balaji" -> "b ˈ æ l ɑː d ʒ i"
            "kubernetes" -> "k u b ɜː n ɛ t s"
            "dopera" -> "d ə p ˈ ɛ ɹ ə"
            "zarya" -> "z ˈ ɑː ɹ i ə"
            "mienai" -> "m i n ˈ a ɪ"
            else -> null
        }
    }

    @Before
    fun setUp() {
        LexiconPronunciations.clearCacheForTest()
        lexiconFile = File.createTempFile("phoneme-planner", ".txt").apply {
            writeText(
                """
                hello || h ə l ˈ o ʊ
                world || w ˈ ɜː l d
                controller || k ə n t ɹ ˈ o ʊ l ə
                controllers || k ə n t ɹ ˈ o ʊ l ə z
                car || k ˈ ɑ ɹ
                like || l ˈ a ɪ k
                multi || m ˈ ʌ l t i
                modal || m ˈ o ʊ d ə l
                l || ˈ ɛ l
                m || ˈ ɛ m
                api || ˈ æ p i
                box || b ˈ ɑ k s
                it's || ɪ t s
                g || ɡ
                p || p
                u || u
                s || ˈ ɛ s
                n || ˈ ɛ n
                us || ˌ ʌ s
                un || ˈ ʌ n
                nasa || n ˈ æ s ɐ
                open || ˈ o ʊ p ə n
                code || k ˈ o ʊ d
                knife || n ˈ a ɪ f
                mr. || m ˈ ɪ s t ɚ
                baton rouge || b æ t ɑ n ɹ ˈ u ʒ
                """.trimIndent(),
            )
        }
    }

    @After
    fun tearDown() {
        lexiconFile.delete()
        LexiconPronunciations.clearCacheForTest()
    }

    @Test
    fun `known sentence keeps the text path`() {
        assertNull(planner().plan("hello world"))
        assertNull(planner().plan("Baton Rouge"))
        assertNull(planner().plan("LLM"))
    }

    @Test
    fun `oov word produces phones for the whole sentence`() {
        assertEquals(
            "həlˈoʊ bˈælɑːdʒi",
            phonemes(planner().plan("hello Balaji")),
        )
    }

    @Test
    fun `known phrases are used in a sentence that also needs g2p`() {
        assertEquals(
            "bætɑnɹˈuʒ bˈælɑːdʒi",
            phonemes(planner().plan("Baton Rouge Balaji")),
        )
    }

    @Test
    fun `oov possessive gets a generated suffix`() {
        assertEquals(
            "bˈælɑːdʒiz kˈɑɹ",
            phonemes(planner().plan("Balaji's car")),
        )
    }

    @Test
    fun `known possessives keep their own word and add the suffix`() {
        // "company" must not become "companies"; the possessive adds /z/ to the singular.
        assertEquals(
            "kəntɹˈoʊləz kˈɑɹ",
            phonemes(planner().plan("controller's car")),
        )
    }

    @Test
    fun `a generated suffix forces the phoneme path`() {
        assertNotNull(planner().plan("controller's"))
        // A known plural needs no generated suffix, so it keeps the native path.
        assertNull(planner().plan("controllers"))
    }

    @Test
    fun `plural possessive uses the plural form`() {
        // A known plural stays on the text path; an OOV plural gets the generated /z/.
        assertNull(planner().plan("controllers' car"))
        assertEquals("ˈæpiz kˈɑɹ", phonemes(planner().plan("APIs' car")))
    }

    @Test
    fun `oov plural uses its known singular and the plural suffix`() {
        // `api` is a dictionary entry, so "APIs" is not split into "ap is".
        assertEquals("ˈæpiz", phonemes(planner().plan("APIs")))
    }

    @Test
    fun `acronym plural keeps the letters and attaches the suffix`() {
        // No "gpu" entry: the letters are spelled and /z/ is attached to the final one.
        assertEquals("ɡ p uz", phonemes(planner().plan("GPUs")))
    }

    @Test
    fun `all caps acronym keeps its final letter`() {
        // `AWS`, `DNS` and `GPS` are genuine acronyms, so an all-caps token is spelled as-is.
        assertNull(planner().plan("GPUS"))
        assertNull(planner().plan("AWS"))
    }

    @Test
    fun `all caps initialisms whose lowercase word is known are spelled`() {
        // The lexicon lookup is case-insensitive: `US`/`UN` must not resolve to the words "us"/"un".
        assertEquals(
            "u ˈɛs bˈælɑːdʒi",
            phonemes(planner().plan("US Balaji")),
        )
        assertEquals(
            "u ˈɛn bˈælɑːdʒi",
            phonemes(planner().plan("UN Balaji")),
        )
    }

    @Test
    fun `known acronym words keep their dictionary pronunciation`() {
        // NASA is stored as a word, so the forced-initialism rule must not spell it.
        assertNull(planner().plan("NASA"))
    }

    @Test
    fun `sibilant plural gets the extra syllable`() {
        assertEquals("bˈɑksɪz", phonemes(planner().plan("boxes")))
    }

    @Test
    fun `known contraction keeps its dictionary entry`() {
        assertNull(planner().plan("hello it's"))
    }

    @Test
    fun `singular word ending in es falls through to g2p`() {
        // "Kubernetes" must not lose its "-es" and become "ku bernet"; it is not a plural.
        assertEquals("kubɜːnɛts", phonemes(planner().plan("Kubernetes")))
    }

    @Test
    fun `accented oov words are folded before g2p`() {
        // A French proper noun such as "d'Opéra" must not reject the whole sentence: that would
        // send every OOV word in it, including "Zarya", to the text path's letter spelling.
        assertEquals(
            "həlˈoʊ dəpˈɛɹə zˈɑːɹiə",
            phonemes(planner().plan("hello d'Opéra Zarya")),
        )
    }

    @Test
    fun `oov hyphen parts become separate words`() {
        assertEquals(
            "bˈælɑːdʒi lˈaɪk",
            phonemes(planner().plan("Balaji-like")),
        )
    }

    @Test
    fun `known hyphen parts stay one word`() {
        assertEquals(
            "həlˈoʊwˈɜːld bˈælɑːdʒi",
            phonemes(planner().plan("hello-world Balaji")),
        )
    }

    @Test
    fun `known camel case parts keep the text path`() {
        // Both parts are dictionary words, so the text path can speak the split without phones.
        assertNull(planner().plan("OpenCode"))
    }

    @Test
    fun `camel case part with an unknown word is resolved separately`() {
        // `mienai` reaches G2P; `Knife` keeps its dictionary phones. They must stay two words.
        assertEquals("minˈaɪ nˈaɪf", phonemes(planner().plan("mienaiKnife")))
    }

    @Test
    fun `camel case part inside a hyphen compound keeps its words separate`() {
        // "OpenCode" is two known words; the hyphen must not glue them back into one.
        assertEquals(
            "ˈoʊpən kˈoʊd lˈaɪk bˈælɑːdʒi",
            phonemes(planner().plan("OpenCode-like Balaji")),
        )
    }

    @Test
    fun `punctuation is preserved`() {
        assertEquals(
            "həlˈoʊ bˈælɑːdʒi.",
            phonemes(planner().plan("hello Balaji.")),
        )
        assertEquals(
            "həlˈoʊ bˈælɑːdʒi, wˈɜːld",
            phonemes(planner().plan("hello Balaji, world")),
        )
    }

    @Test
    fun `dotted abbreviations use the lexicon key`() {
        assertEquals(
            "həlˈoʊ mˈɪstɚ. bˈælɑːdʒi",
            phonemes(planner().plan("hello Mr. Balaji")),
        )
    }

    /**
     * The native lexicon frontend concatenates a word's phones and only emits a space token between
     * words. The space is a real symbol in Piper's `tokens.txt`, so a space between every phone
     * becomes a word boundary and makes the whole sentence sound wrong.
     */
    @Test
    fun `phones inside a word are not separated by a space`() {
        val plan = planner().plan("hello Balaji")
        assertNotNull(plan)
        val text = phonemes(plan)!!
        assertEquals(1, text.count { it == ' ' })
        assertFalse(text.contains("h ə l"))
    }

    @Test
    fun `unknown model phone falls back to the text path`() {
        val withoutB = ModelPhoneInventory.fromSymbols(
            listOf("h", "ə", "l", "ˈ", "o", "ʊ", "z"),
        )
        assertNull(planner(withoutB).plan("hello Balaji"))
    }

    private fun planner(phoneInventory: ModelPhoneInventory = inventory): PhonemePlanner = PhonemePlanner(
        index = index,
        pronunciations = LexiconPronunciations.load(lexiconFile),
        g2p = g2p,
        inventory = phoneInventory,
    )

    private fun phonemes(codepoints: IntArray?): String? = codepoints?.let { String(it, 0, it.size) }
}
