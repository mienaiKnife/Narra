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

import com.mienaiknife.narra.domain.models.TtsModelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SherpaTtsEngineTest {
    @Test
    fun testLexiconIsRequiredForPhonemeBasedModels() {
        listOf(
            TtsModelType.VITS,
            TtsModelType.MATCHA,
            TtsModelType.KOKORO,
            TtsModelType.ZIPVOICE,
            TtsModelType.KITTEN,
        ).forEach { type ->
            assertTrue("$type should require a lexicon", SherpaTtsEngine.requiresLexicon(type))
        }
    }

    @Test
    fun testLexiconIsNotRequiredForSelfContainedFrontends() {
        assertFalse(SherpaTtsEngine.requiresLexicon(TtsModelType.POCKET))
        assertFalse(SherpaTtsEngine.requiresLexicon(TtsModelType.SUPERTONIC))
    }

    @Test
    fun testPhonemeInputIsSupportedWhereTheNativeApiSupportsIt() {
        listOf(
            TtsModelType.VITS,
            TtsModelType.MATCHA,
            TtsModelType.KOKORO,
            TtsModelType.KITTEN,
        ).forEach { type ->
            assertTrue("$type should accept phoneme_codepoints", SherpaTtsEngine.supportsPhonemeInput(type))
        }

        listOf(
            TtsModelType.ZIPVOICE,
            TtsModelType.POCKET,
            TtsModelType.SUPERTONIC,
        ).forEach { type ->
            assertFalse("$type should keep the text path", SherpaTtsEngine.supportsPhonemeInput(type))
        }
    }

    @Test
    fun testPronunciationFallbackIsEnglishOnly() {
        assertTrue(SherpaTtsEngine.hasPronunciationFallback("en"))
        assertTrue(SherpaTtsEngine.hasPronunciationFallback("en-US"))
        assertFalse(SherpaTtsEngine.hasPronunciationFallback("de"))
        assertFalse(SherpaTtsEngine.hasPronunciationFallback("fr-FR"))
    }

    @Test
    fun testEstimateWordBoundaries() {
        val text = "Hello world"
        val totalSamples = 1000

        // weights: H(1), e(1), l(1), l(1), o(1), ' '(1.2), w(1), o(1), r(1), l(1), d(1)
        // total weight = 5*1 + 1.2 + 5*1 = 11.2
        // Hello: start 0, end 5. weight = 5. samples = (5 / 11.2) * 1000 = 446.4 -> 446
        // world: start 6, end 11. weight = 5. offset weight before = 6.2.
        // start sample = (6.2 / 11.2) * 1000 = 553.5 -> 553
        // end sample = (11.2 / 11.2) * 1000 = 1000

        val boundaries = SherpaTtsEngine.estimateWordBoundaries(text, totalSamples, null)

        assertEquals(2, boundaries.size)

        assertEquals(0, boundaries[0].startChar)
        assertEquals(5, boundaries[0].endChar)
        assertEquals(0, boundaries[0].startSample)
        assertEquals(446, boundaries[0].endSample)

        assertEquals(6, boundaries[1].startChar)
        assertEquals(11, boundaries[1].endChar)
        assertEquals(553, boundaries[1].startSample)
        assertEquals(1000, boundaries[1].endSample)
    }

    @Test
    fun testEstimateWordBoundariesSkipsStandalonePunctuation() {
        // The normalizer separates parentheses from words, so the estimator sees "(", ")" as
        // tokens of their own. They are not words and must not get a highlight boundary.
        val text = "Some ( parenthetical ) words"

        val boundaries = SherpaTtsEngine.estimateWordBoundaries(text, 1000, null)

        assertEquals(
            listOf("Some", "parenthetical", "words"),
            boundaries.map { text.substring(it.startChar, it.endChar) },
        )
    }

    @Test
    fun testEstimateWordBoundariesExcludesQuotesAttachedToWords() {
        // The normalizer keeps an apostrophe used as a single quote attached to the word so
        // contractions stay pronounceable; the highlight still covers only the word.
        val text = "He said 'hello' now"

        val boundaries = SherpaTtsEngine.estimateWordBoundaries(text, 1000, null)

        assertEquals(
            listOf("He", "said", "hello", "now"),
            boundaries.map { text.substring(it.startChar, it.endChar) },
        )
    }

    @Test
    fun testEmptyText() {
        val boundaries = SherpaTtsEngine.estimateWordBoundaries("", 1000, null)
        assertTrue(boundaries.isEmpty())
    }

    @Test
    fun testWhitespaceOnly() {
        val boundaries = SherpaTtsEngine.estimateWordBoundaries("   ", 1000, null)
        assertTrue(boundaries.isEmpty())
    }

    @Test
    fun testPartialEstimationDoesNotCompress() {
        val text = "The quick brown fox"
        val projectedTotal = 10000

        // Without full samples the estimator maps the whole projected duration across the text,
        // so the last word should end near the projected total rather than being compressed.
        val boundaries = SherpaTtsEngine.estimateWordBoundaries(text, projectedTotal, null)

        assertEquals(4, boundaries.size)
        assertTrue(
            "Last word should end near projected total, but was ${boundaries.last().endSample}",
            boundaries.last().endSample > 8000,
        )
    }

    @Test
    fun testSpeechBoundsTrimSilence() {
        // One second of (near) silence with a burst of speech in the middle.
        val samples = FloatArray(1000)
        for (i in 400 until 600) {
            samples[i] = 1.0f
        }

        val bounds = SherpaTtsEngine.detectSpeechBounds(samples)
        assertEquals(400, bounds.first)
        assertEquals(600, bounds.second)
    }

    @Test
    fun testCharWeightPunctuation() {
        assertEquals(3.0f, SherpaTtsEngine.getCharWeight('!'))
        assertEquals(2.0f, SherpaTtsEngine.getCharWeight(','))
        assertEquals(1.2f, SherpaTtsEngine.getCharWeight(' '))
        assertEquals(0.1f, SherpaTtsEngine.getCharWeight('('))
        assertEquals(1.0f, SherpaTtsEngine.getCharWeight('a'))
    }

    @Test
    fun testSplitIntoSentences() {
        val text = "First sentence. Second one! Third? Last"
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("First sentence.", "Second one!", "Third?", "Last"), sentences)
    }

    @Test
    fun testSplitIntoSentencesTrimsWhitespaceAndKeepsOffsets() {
        val text = "  One.   Two.  "
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1)

        assertEquals(2, sentences.size)
        assertEquals("One.", text.substring(sentences[0].first, sentences[0].last + 1))
        assertEquals("Two.", text.substring(sentences[1].first, sentences[1].last + 1))
    }

    @Test
    fun testSplitIntoSentencesKeepsClosingQuoteWithSentence() {
        val text = "He said \"stop.\" Then left."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("He said \"stop.\"", "Then left."), sentences)
    }

    @Test
    fun testSplitIntoSentencesDoesNotSplitDecimals() {
        val text = "Pi is 3.14 today."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("Pi is 3.14 today."), sentences)
    }

    @Test
    fun testSplitIntoSentencesHandlesCjkPunctuation() {
        val text = "你好。再见！"
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("你好。", "再见！"), sentences)
    }

    @Test
    fun testSplitIntoSentencesGroupsShortSentences() {
        // "Dr." must not be synthesized as a sentence of its own.
        val text = "Dr. Smith arrived. He was late."
        val sentences = SherpaTtsEngine.splitIntoSentences(text).map { text.substring(it) }

        assertEquals(listOf("Dr. Smith arrived. He was late."), sentences)
    }

    @Test
    fun testSplitIntoSentencesKeepsDottedAbbreviationInsideParentheses() {
        // Regression: "e." used to end a segment, so the engine received "…(e." then "g., a …".
        val text = "Symbols such as pictograms (e.g., a hazard symbol) are used."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testSplitIntoSentencesKeepsTitlesAndNameAbbreviations() {
        val text = "He met the Director-General of UNESCO, Mr. Rene Maheu, who said hello."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testSplitIntoSentencesKeepsDottedInitialisms() {
        val text = "He was the then U.S. Commissioner of Education for the state."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testSplitIntoSentencesKeepsAbbreviationCases() {
        val cases = listOf(
            "Mrs. Jones and Ms. Smith met Prof. Adams at St. Mary.",
            "They compared the two designs vs. the older model.",
            "Bring paper, pens, etc. and a notebook.",
            "The meeting starts at nine a.m. tomorrow morning.",
            "The bus leaves at five p.m. sharp.",
            "See Fig. 3 for the layout and approx. sizes.",
            "Chapter No. 4 covers this in detail.",
            "She earned a Ph.D. in physics last year.",
            "The U.K. and the U.S.A. signed the treaty.",
        )
        cases.forEach { text ->
            assertEquals(text, listOf(text), SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) })
        }
    }

    @Test
    fun testSplitIntoSentencesKeepsSingleLetterInitials() {
        val text = "J. R. R. Tolkien wrote the books."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testSplitIntoSentencesKeepsAbbreviationPeriodInsideBrackets() {
        val text = "These are signals (e.g., braille). Next sentence follows here."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("These are signals (e.g., braille).", "Next sentence follows here."), sentences)
    }

    @Test
    fun testSplitIntoSentencesStillSplitsAfterAbbreviationsEndingASentence() {
        val text = "Mr. Smith arrived at 9. He was late."
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf("Mr. Smith arrived at 9.", "He was late."), sentences)
    }

    @Test
    fun testSplitIntoSentencesRangesStayValid() {
        val text = "Symbols such as pictograms (e.g., a hazard symbol) are used. " +
            "Mr. Rene Maheu of the U.S. Commission said so. J. R. R. Tolkien agreed!"
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1)

        assertTrue(sentences.isNotEmpty())
        var previousLast = -1
        sentences.forEach { range ->
            assertTrue("range start out of bounds: $range", range.first in text.indices)
            assertTrue("range end out of bounds: $range", range.last in text.indices)
            assertTrue("range is empty: $range", range.first <= range.last)
            assertTrue("ranges overlap or are out of order: $range", range.first > previousLast)
            assertTrue("range is whitespace only: $range", text.substring(range).isNotBlank())
            previousLast = range.last
        }
    }

    @Test
    fun testSplitIntoSentencesSplitsLongSentenceAtClauseBoundaries() {
        // A phone synthesizes this voice at ~1.5x real time and a segment is only delivered to
        // playback once it is fully synthesized, so a sentence this long used to delay its own
        // first sample by several seconds.
        val text = "Shared on X by someone with the caption, “Chicken after arriving at Antilia,” " +
            "this almost certainly AI-generated image purports to show a billionaire eating a plate " +
            "of chicken at his family’s Mumbai residence (x.com)."
        val pieces = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertTrue("expected the long sentence to be split: $pieces", pieces.size > 1)
        assertEquals(text, pieces.joinToString(" "))
        pieces.forEach { piece ->
            assertEquals(piece.trim(), piece)
            assertTrue("piece too long (${piece.length}): $piece", piece.length <= 145)
        }
    }

    @Test
    fun testSplitIntoSentencesLeavesLongParentheticalWithoutOutsideBreakWhole() {
        // The only commas are inside the parentheses; cutting there would split an aside mid-way.
        val text = "This sentence has a long aside (which contains, among other things, a great many " +
            "commas and digressions) and then continues well beyond the character limit."
        assertTrue(text.length > 145)
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testSplitIntoSentencesDoesNotSplitInsideNumbers() {
        val text = "The price rose from 1,000 to 2,000, which surprised everyone, and the report " +
            "explained the reasoning at length in an appendix for the curious."
        val pieces = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertTrue(pieces.size > 1)
        assertEquals(text, pieces.joinToString(" "))
        assertTrue(pieces.none { it.startsWith("000") })
        assertTrue(pieces.any { it.contains("from 1,000 to 2,000") })
    }

    @Test
    fun testSplitIntoSentencesLeavesSegmentWithoutClausePunctuationWhole() {
        val text = "This very long sentence deliberately avoids every kind of clause punctuation so " +
            "there is nowhere sensible to divide it without cutting a phrase apart mid way through " +
            "the sentence and changing how it is spoken."
        assertTrue(text.length > 145)
        val sentences = SherpaTtsEngine.splitIntoSentences(text, minWords = 1).map { text.substring(it) }

        assertEquals(listOf(text), sentences)
    }

    @Test
    fun testIsAbbreviationPeriod() {
        assertTrue(SherpaTtsEngine.isAbbreviationPeriod("e.g.", 1))
        assertTrue(SherpaTtsEngine.isAbbreviationPeriod("the U.S. Commissioner", 7))
        assertTrue(SherpaTtsEngine.isAbbreviationPeriod("J. R. R. Tolkien", 1))
        assertTrue(SherpaTtsEngine.isAbbreviationPeriod("signed by Mr. Smith", 12))
        assertFalse(SherpaTtsEngine.isAbbreviationPeriod("One sentence. Two", 12))
        assertFalse(SherpaTtsEngine.isAbbreviationPeriod("text without period", 4))
    }

    @Test
    fun testSplitIntoSentencesSplitsOnceEnoughWordsAccumulate() {
        val text = "This first sentence has six words. This second sentence also has six words."
        val sentences = SherpaTtsEngine.splitIntoSentences(text).map { text.substring(it) }

        assertEquals(
            listOf(
                "This first sentence has six words.",
                "This second sentence also has six words.",
            ),
            sentences,
        )
    }

    @Test
    fun testFramesPlayedSinceHandlesCounterWrap() {
        assertEquals(0, SherpaTtsEngine.framesPlayedSince(100, 100))
        assertEquals(400, SherpaTtsEngine.framesPlayedSince(500, 100))

        // The audio track's head is a 32-bit counter and wraps back to zero.
        val nearWrap = 0xFFFF_FF00L
        assertEquals(356, SherpaTtsEngine.framesPlayedSince(100, nearWrap))
    }

    @Test
    fun testComputeStartThresholdFramesStartsQuicklyForShortClips() {
        val sampleRate = 24_000
        val capacityFrames = sampleRate * 15
        val threshold = SherpaTtsEngine.computeStartThresholdFrames(
            sampleRate = sampleRate,
            minBufferBytes = 1920 * Float.SIZE_BYTES,
            capacityFrames = capacityFrames,
        )

        assertEquals(1200, threshold)
    }

    @Test
    fun testComputeStartThresholdFramesRespectsSmallerMinBufferAndCapacity() {
        assertEquals(
            256,
            SherpaTtsEngine.computeStartThresholdFrames(
                sampleRate = 24_000,
                minBufferBytes = 256 * Float.SIZE_BYTES,
                capacityFrames = 360_000,
            ),
        )
        assertEquals(
            500,
            SherpaTtsEngine.computeStartThresholdFrames(
                sampleRate = 24_000,
                minBufferBytes = -1,
                capacityFrames = 500,
            ),
        )
    }
}
