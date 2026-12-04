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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextPreparerTest {
    /**
     * A small stand-in for the merged English lexicon. It contains the supplement words, the
     * single letters the native engine can say, and the pieces the decomposition tests rely on.
     */
    private val vocabulary = LexiconIndex.fromWords(
        singleWords = listOf(
            "a", "an", "and", "answered", "busy", "car", "controllers", "controller",
            "company", "disagree", "download", "fact", "glasses", "her",
            "here", "is", "it", "it's", "known", "leave", "let's", "like", "met", "modal",
            "multi", "ness", "notes", "or", "people", "per", "purple", "seem", "smart",
            "take", "technician", "the", "to", "told", "two", "use", "we", "well", "woke",
            "able", "api", "bot", "chat", "city", "john", "rose", "seems",
            "be", "first", "must", "one", "read", "spelling", "us", "un", "nasa",
        ),
    )

    private fun prepared(input: String): String = SpeechTextPreparer.prepare(input, vocabulary).text

    @Test
    fun `known text is unchanged`() {
        val text = "The technician seems busy."
        assertEquals(text, prepared(text))
    }

    @Test
    fun `supplement words are left for the native engine instead of being spelled`() {
        assertEquals("her or per seem technician", prepared("her or per seem technician"))
    }

    @Test
    fun `contractions are kept intact`() {
        assertEquals("It's here.", prepared("It's here."))
        assertEquals("Let's use it.", prepared("Let's use it."))
    }

    @Test
    fun `possessive keeps the known singular instead of pluralizing it`() {
        // The native text path cannot append the possessive /z/; changing the number would be
        // worse, so the singular is spoken. The phoneme path adds the suffix.
        assertEquals("The company car.", prepared("The company's car."))
    }

    @Test
    fun `plural uses the known singular stem before a compound split`() {
        assertEquals("api", prepared("APIs"))
        assertEquals("G P U", prepared("GPUs"))
    }

    @Test
    fun `es and ies plurals restore the stem instead of a shorter word`() {
        assertEquals("use", prepared("uses"))
        assertEquals("rose", prepared("roses"))
        assertEquals("city", prepared("cities"))
    }

    @Test
    fun `plural possessive drops the apostrophe`() {
        assertEquals("The controllers car.", prepared("The controllers' car."))
    }

    @Test
    fun `possessive falls back to the known stem`() {
        // "John" is known but "Johns" is not, so the possessive is dropped rather than read "ess".
        assertEquals("john car.", prepared("John's car."))
    }

    @Test
    fun `unknown possessive spells the stem and never emits a separate s`() {
        assertEquals("b a l a j i car.", prepared("Balaji's car."))
        assertFalse(prepared("Balaji's car.").split(' ').contains("s"))
    }

    @Test
    fun `unknown names are spelled`() {
        assertEquals(
            "b a l a j i and a n d r e e s s e n disagree.",
            prepared("Balaji and Andreessen disagree."),
        )
    }

    @Test
    fun `short all caps acronyms are spelled`() {
        assertEquals("An L L M is here.", prepared("An LLM is here."))
    }

    @Test
    fun `all caps initialisms are spelled even when the lowercase word is known`() {
        // The native lookup is case-insensitive, so `US`/`UN` would otherwise be read as "us"/"un".
        assertEquals("The U S and U N met.", prepared("The US and UN met."))
        // A dotted initialism reaches the same token through the normalizer.
        assertEquals("The U S met.", prepared("The U.S. met."))
    }

    @Test
    fun `known acronym words are not spelled`() {
        // NASA is in the lexicon with a word pronunciation, so it must stay on the text path.
        assertEquals("NASA is here.", prepared("NASA is here."))
    }

    @Test
    fun `all caps initialism possessive keeps the letters`() {
        assertEquals("The U S car.", prepared("The US's car."))
    }

    @Test
    fun `all caps initialism inside a hyphen compound is spelled`() {
        assertEquals("a U S like fact", prepared("a US-like fact"))
    }

    @Test
    fun `unknown compounds are decomposed into known words`() {
        assertEquals("multi modal", prepared("multimodal"))
        assertEquals("woke ness", prepared("wokeness"))
        assertEquals("download able", prepared("downloadable"))
        assertEquals("smart glasses", prepared("smartglasses"))
        assertEquals("chat bot", prepared("chatbot"))
    }

    @Test
    fun `pascal case compounds are split at their case boundaries`() {
        val index = LexiconIndex.fromWords(listOf("open", "code", "xml", "parser", "client"))

        assertEquals("open code", SpeechTextPreparer.prepare("OpenCode", index).text)
        assertEquals("xml parser client", SpeechTextPreparer.prepare("XMLParserClient", index).text)
    }

    @Test
    fun `camel case compounds split even when one part is unknown`() {
        // `mienai` is not a dictionary word, so it is still handled by the normal fallback.
        val index = LexiconIndex.fromWords(listOf("knife"))

        assertEquals("m i e n a i knife", SpeechTextPreparer.prepare("mienaiKnife", index).text)
    }

    @Test
    fun `a camel case word that is itself known is left alone`() {
        val index = LexiconIndex.fromWords(listOf("open", "code", "opencode"))

        assertEquals("OpenCode", SpeechTextPreparer.prepare("OpenCode", index).text)
    }

    @Test
    fun `camel case possessive keeps the split stem`() {
        val index = LexiconIndex.fromWords(listOf("open", "code", "car"))

        assertEquals("open code car", SpeechTextPreparer.prepare("OpenCode's car", index).text)
    }

    @Test
    fun `known spoken form stops before spelling`() {
        assertEquals("multi modal", SpeechTextPreparer.knownSpokenForm("multimodal", vocabulary))
        assertEquals("woke ness", SpeechTextPreparer.knownSpokenForm("wokeness", vocabulary))
        assertEquals("company", SpeechTextPreparer.knownSpokenForm("company's", vocabulary))
        assertNull(SpeechTextPreparer.knownSpokenForm("Balaji", vocabulary))
    }

    @Test
    fun `hyphenated words with known pieces are left alone`() {
        assertEquals("a well-known fact", prepared("a well-known fact"))
    }

    @Test
    fun `hyphenated words with an unknown piece are spoken separately`() {
        // The native frontend joins hyphen pieces, which would hide the spelled word.
        assertEquals("a b a l a j i like fact", prepared("a Balaji-like fact"))
    }

    @Test
    fun `components of multi word lexicon entries are not rewritten`() {
        val index = LexiconIndex.fromWords(
            singleWords = listOf("i", "am"),
            phraseWords = listOf("baton", "rouge"),
        )

        assertEquals("I am Baton rouge.", SpeechTextPreparer.prepare("I am Baton rouge.", index).text)
    }

    @Test
    fun `rewrites map back into the original word`() {
        val original = "Balaji's notes."
        val speech = SpeechTextPreparer.prepare(original, vocabulary)

        assertEquals("b a l a j i notes.", speech.text)
        val wordStart = original.indexOf("Balaji")
        val wordEnd = wordStart + "Balaji's".length
        for (index in 0 until "b a l a j i".length) {
            val range = speech.sourceRange(index, index + 1)
            assertNotNull("missing source mapping for rewritten character $index", range)
            assertTrue("range ${range!!} must stay inside the word", range.first >= wordStart)
            assertTrue("range $range must stay inside the word", range.last < wordEnd)
        }

        val notesStart = speech.text.indexOf("notes")
        val notesRange = speech.sourceRange(notesStart, notesStart + "notes".length)!!
        assertEquals("notes", original.substring(notesRange.first, notesRange.last + 1))
    }

    @Test
    fun `numbers are still expanded before the lexicon pass`() {
        assertEquals("met two people", prepared("met 2 people"))
    }

    @Test
    fun `words inside parentheses survive the lexicon pass`() {
        // Logcat showed "OOV word skipped: '(or'": the bracket glued itself to the known word, so
        // the normalizer now spaces it out and the lexicon lookup sees "or" on its own.
        assertEquals("( or )", prepared("(or)"))
        assertEquals("( spelling )", prepared("(spelling)"))
    }

    @Test
    fun `acronyms inside parentheses are still spelled`() {
        assertEquals("( N R P )", prepared("(NRP)"))
    }

    @Test
    fun `quoted sentences keep every word`() {
        assertEquals(
            "\" One must first be able to read \".",
            prepared("\"One must first be able to read\"."),
        )
    }

    @Test
    fun `no index returns the normalized text unchanged`() {
        val speech = SpeechTextPreparer.prepare("Balaji met 2 people.", index = null)

        assertEquals("Balaji met two people.", speech.text)
    }

    @Test
    fun `empty and whitespace input does not crash`() {
        assertEquals("", SpeechTextPreparer.prepare("", vocabulary).text)
        assertEquals("   ", SpeechTextPreparer.prepare("   ", vocabulary).text)
        assertEquals("", SpeechTextPreparer.prepare("", null).text)
    }

    @Test
    fun `very long words and un foldable letters are left alone`() {
        val longWord = "a".repeat(41)
        assertEquals(longWord, prepared(longWord))

        // Greek letters cannot be folded to ASCII and are left for the native frontend.
        assertEquals("Ελλάδα", prepared("Ελλάδα"))
    }
}
