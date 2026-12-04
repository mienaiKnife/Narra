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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForcedAlignmentMappingTest {
    private val sampleRate = 1000

    private fun word(text: String, start: Float, end: Float) = AlignedWord(text, start, end)

    @Test
    fun `maps every aligned word to its character range and sample span`() {
        val text = "Hello world"
        val boundaries = requireNotNull(
            SherpaTtsEngine.alignedWordBoundaries(
                text = text,
                words = listOf(word("hello", 0.1f, 0.4f), word("world", 0.5f, 0.9f)),
                sampleRate = sampleRate,
                totalFrames = 1000,
            ),
        )

        assertEquals(2, boundaries.size)
        assertEquals(SherpaTtsEngine.WordBoundary(0, 5, 100, 400), boundaries[0])
        assertEquals(SherpaTtsEngine.WordBoundary(6, 11, 500, 900), boundaries[1])
    }

    @Test
    fun `punctuation only tokens are not sent to the aligner`() {
        val text = "Hello , world"
        val tokens = SherpaTtsEngine.spokenTokens(text)

        assertEquals(2, tokens.size)
        assertEquals(0..4, tokens[0])
        assertEquals(8..12, tokens[1])
    }

    @Test
    fun `a sentence ending in punctuation still maps`() {
        val boundaries = requireNotNull(
            SherpaTtsEngine.alignedWordBoundaries(
                text = "Hello world.",
                words = listOf(word("hello", 0f, 0.5f), word("world", 0.5f, 1f)),
                sampleRate = sampleRate,
                totalFrames = 1000,
            ),
        )

        assertEquals(2, boundaries.size)
        assertEquals(6, boundaries[1].startChar)
        assertEquals(12, boundaries[1].endChar)
    }

    @Test
    fun `drops the mapping when the aligner skipped a word`() {
        val boundaries = SherpaTtsEngine.alignedWordBoundaries(
            text = "Hello brave new world",
            words = listOf(word("hello", 0f, 0.2f), word("new", 0.4f, 0.6f), word("world", 0.6f, 1f)),
            sampleRate = sampleRate,
            totalFrames = 1000,
        )

        assertNull("a mismatch must fall back to the estimate", boundaries)
    }

    @Test
    fun `drops the mapping when the aligner found nothing`() {
        val boundaries = SherpaTtsEngine.alignedWordBoundaries(
            text = "Hello world",
            words = emptyList(),
            sampleRate = sampleRate,
            totalFrames = 1000,
        )

        assertNull(boundaries)
    }

    @Test
    fun `clamps malformed intervals so the highlight never moves backwards`() {
        val boundaries = requireNotNull(
            SherpaTtsEngine.alignedWordBoundaries(
                text = "one two three",
                words = listOf(
                    word("one", 0.5f, 0.6f),
                    // Starts before the previous word and ends past the audio.
                    word("two", 0.4f, 10f),
                    word("three", 0.8f, 0.9f),
                ),
                sampleRate = sampleRate,
                totalFrames = 1000,
            ),
        )

        assertEquals(3, boundaries.size)
        assertEquals(500, boundaries[0].startSample)
        assertEquals(600, boundaries[0].endSample)
        // The second word is pulled forward to the end of the first and clipped to the audio.
        assertEquals(600, boundaries[1].startSample)
        assertEquals(1000, boundaries[1].endSample)
        // The third cannot start before the second ends, so it collapses onto the last frame.
        assertEquals(1000, boundaries[2].startSample)
        assertEquals(1000, boundaries[2].endSample)
    }

    @Test
    fun `merges spelled letters back into the displayed word`() {
        // `SpeechTextPreparer` maps `ChatGPT` -> `c h a t g p t`, and each letter maps back into a
        // slice of the displayed word, so the slices are merged into one highlight.
        val boundaries = listOf(
            SherpaTtsEngine.WordBoundary(0, 1, 0, 100),
            SherpaTtsEngine.WordBoundary(1, 2, 100, 200),
            SherpaTtsEngine.WordBoundary(2, 3, 200, 300),
            SherpaTtsEngine.WordBoundary(3, 4, 300, 400),
            SherpaTtsEngine.WordBoundary(4, 5, 400, 500),
            SherpaTtsEngine.WordBoundary(5, 6, 500, 600),
            SherpaTtsEngine.WordBoundary(6, 7, 600, 700),
        )

        val merged = SherpaTtsEngine.mergeAdjacentBoundaries(boundaries, "ChatGPT")

        assertEquals(listOf(SherpaTtsEngine.WordBoundary(0, 7, 0, 700)), merged)
    }

    @Test
    fun `keeps words joined by an em dash as separate highlights`() {
        // The normalizer reads an em dash as ", ", so the token before it maps back to the word
        // plus the dash and the next token starts on the following letter. Their ranges touch, but
        // they are two displayed words and must stay two highlights.
        val text = "Press photograph—annotated"
        val speech = SpeechTextNormalizer.normalize(text)
        val boundaries = SherpaTtsEngine.spokenTokens(speech.text).mapIndexed { index, token ->
            SherpaTtsEngine.WordBoundary(token.first, token.last + 1, index * 100, index * 100 + 80)
        }

        val mapped = SherpaTtsEngine.mergeAdjacentBoundaries(
            SherpaTtsEngine.mapToSource(speech, boundaries),
            text,
        )

        assertEquals(
            listOf(
                SherpaTtsEngine.WordBoundary(0, 5, 0, 80),
                SherpaTtsEngine.WordBoundary(6, 17, 100, 180),
                SherpaTtsEngine.WordBoundary(17, 26, 200, 280),
            ),
            mapped,
        )
    }

    @Test
    fun `does not highlight the parentheses around a word`() {
        // The normalizer separates the brackets from the word for pronunciation. The estimator must
        // not turn them into boundaries, and the merge must not pull them into the word highlight.
        val text = "Read the note (parenthetical) now"
        val speech = SpeechTextNormalizer.normalize(text)
        val boundaries = SherpaTtsEngine.estimateWordBoundaries(speech.text, 1000, null)

        val mapped = SherpaTtsEngine.mergeAdjacentBoundaries(
            SherpaTtsEngine.mapToSource(speech, boundaries),
            text,
        )

        assertEquals(
            listOf("Read", "the", "note", "parenthetical", "now"),
            mapped.map { text.substring(it.startChar, it.endChar) },
        )
    }

    @Test
    fun `keeps separate words separate`() {
        val boundaries = listOf(
            SherpaTtsEngine.WordBoundary(0, 2, 0, 100),
            SherpaTtsEngine.WordBoundary(3, 6, 100, 250),
        )

        assertEquals(boundaries, SherpaTtsEngine.mergeAdjacentBoundaries(boundaries, "Hello world"))
    }

    @Test
    fun `merging an empty or single boundary list keeps it unchanged`() {
        assertTrue(SherpaTtsEngine.mergeAdjacentBoundaries(emptyList(), "word").isEmpty())
        val single = listOf(SherpaTtsEngine.WordBoundary(0, 5, 0, 100))
        assertEquals(single, SherpaTtsEngine.mergeAdjacentBoundaries(single, "Hello"))
    }
}
