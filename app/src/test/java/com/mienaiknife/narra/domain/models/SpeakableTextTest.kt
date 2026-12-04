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
package com.mienaiknife.narra.domain.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakableTextTest {
    private fun identity(text: String) = SpeakableText(text, IntArray(text.length) { it })

    @Test
    fun `mapTtsToOriginal maps exclusive end to original length`() {
        val speakable = identity("Hello world")
        assertEquals(11, speakable.mapTtsToOriginal(11))
        assertEquals(11, speakable.mapTtsToOriginal(99))
    }

    @Test
    fun `mapTtsToOriginal maps transliterated exclusive end past the last entry`() {
        // "Æ" (1 original char) transliterated to "AE" (2 TTS chars), both mapping to index 0.
        val speakable = SpeakableText("AE", intArrayOf(0, 0))
        assertEquals(0, speakable.mapTtsToOriginal(0))
        assertEquals(1, speakable.mapTtsToOriginal(2))
    }

    @Test
    fun `mapTtsRangeToOriginal leaves normal word ranges unchanged`() {
        val speakable = identity("Hello brave world")
        assertEquals(0 until 5, speakable.mapTtsRangeToOriginal(0, 5))
        assertEquals(6 until 11, speakable.mapTtsRangeToOriginal(6, 11))
        assertEquals(12 until 17, speakable.mapTtsRangeToOriginal(12, 17))
    }

    @Test
    fun `mapTtsRangeToOriginal expands every word of a replacement to its whole span`() {
        // "https://t.co/path" (17 chars) is spoken as "link to t.co" (12 chars).
        val spoken = "link to t.co"
        val original = "https://t.co/path"
        val speakable =
            SpeakableText(
                text = spoken,
                ttsToOriginalMap = IntArray(spoken.length) { it * original.length / spoken.length },
                replacements = listOf(
                    SpeakableReplacement(spoken.indices, original.indices),
                ),
            )

        assertEquals(original.indices, speakable.mapTtsRangeToOriginal(0, 4))
        assertEquals(original.indices, speakable.mapTtsRangeToOriginal(5, 7))
        assertEquals(original.indices, speakable.mapTtsRangeToOriginal(8, 12))
    }

    @Test
    fun `mapTtsRangeToOriginal keeps normal text when a range also touches a replacement`() {
        val original = "A https://t.co B"
        val spoken = "A link to t.co B"
        val speakable =
            SpeakableText(
                text = spoken,
                ttsToOriginalMap = IntArray(spoken.length) { it },
                replacements = listOf(
                    SpeakableReplacement(ttsRange = 2 until 14, originalRange = 2 until 14),
                ),
            )

        // "A link to t.co" covers normal text plus the replacement; it must not shrink to the URL.
        assertEquals(0 until 14, speakable.mapTtsRangeToOriginal(0, 14))
        // A range after the replacement stays exactly where it was.
        assertEquals(15 until 16, speakable.mapTtsRangeToOriginal(15, 16))
    }

    @Test
    fun `mapOriginalToTts maps an index inside a replacement to the announcement start`() {
        val original = "https://t.co/path"
        val spoken = "link to t.co"
        val replacement = SpeakableReplacement(ttsRange = spoken.indices, originalRange = original.indices)
        val speakable =
            SpeakableText(
                text = spoken,
                ttsToOriginalMap = IntArray(spoken.length) { it * original.length / spoken.length },
                replacements = listOf(replacement),
            )

        assertEquals(0, speakable.mapOriginalToTts(0))
        assertEquals(0, speakable.mapOriginalToTts(9))
        assertEquals(0, speakable.mapOriginalToTts(original.lastIndex))
    }

    @Test
    fun `mapTtsRangeToOriginal returns an empty range for an empty request`() {
        assertTrue(identity("Hello").mapTtsRangeToOriginal(2, 2).isEmpty())
        assertTrue(SpeakableText("").mapTtsRangeToOriginal(0, 0).isEmpty())
    }

    @Test
    fun `expandToWordRange expands sub-word ranges to the whole hyphenated word`() {
        val speakable = identity("Ex-FTC boss")
        assertEquals(0 until 6, speakable.expandToWordRange(0, 2))
        assertEquals(0 until 6, speakable.expandToWordRange(3, 6))
        assertEquals(7 until 11, speakable.expandToWordRange(7, 11))
    }

    @Test
    fun `expandToWordRange expands numeric compounds`() {
        val speakable = identity("a 92-year-old precedent")
        assertEquals(2 until 13, speakable.expandToWordRange(2, 4))
        assertEquals(2 until 13, speakable.expandToWordRange(5, 9))
        assertEquals(2 until 13, speakable.expandToWordRange(10, 13))
    }

    @Test
    fun `expandToWordRange keeps whole-word ranges unchanged`() {
        val speakable = identity("Hello world")
        assertEquals(6 until 11, speakable.expandToWordRange(6, 11))
    }

    @Test
    fun `expandToWordRange preserves multi-word ranges like dates`() {
        // "On April 10, 2026 we ship" -> "April 10, 2026" spans [3, 17)
        val speakable = identity("On April 10, 2026 we ship")
        assertEquals(3 until 17, speakable.expandToWordRange(3, 17))
    }

    @Test
    fun `expandToWordRange preserves multi-word phrases`() {
        val speakable = identity("New York City is big")
        assertEquals(0 until 13, speakable.expandToWordRange(0, 13))
    }

    @Test
    fun `expandToWordRange never extends past trailing whitespace`() {
        // Reported range includes the space after the date but not the next word.
        val speakable = identity("April 10, 2026 next")
        assertEquals(0 until 15, speakable.expandToWordRange(0, 15))
    }

    @Test
    fun `expandToWordRange still widens a sub-word range inside a date`() {
        // "10" reported on its own inside "April 10, 2026" should widen to "10,".
        val speakable = identity("April 10, 2026 next")
        assertEquals(6 until 9, speakable.expandToWordRange(6, 8))
    }

    @Test
    fun `expandToWordRange skips leading whitespace`() {
        val speakable = identity("Hi there")
        assertEquals(3 until 8, speakable.expandToWordRange(2, 4))
    }

    @Test
    fun `expandToWordRange stops at an em dash instead of merging the next word`() {
        // The speech normalizer rewrites "—" as ", ", so the reported word ends on the dash.
        val speakable = identity("Press photograph—annotated with a circle")
        val range = speakable.expandToWordRange(6, 17)
        assertEquals("photograph—", speakable.text.substring(range.first, range.last + 1))
        assertEquals(17 until 26, speakable.expandToWordRange(17, 20))
    }

    @Test
    fun `expandToWordRange treats en dashes as word boundaries`() {
        val speakable = identity("her finger–with the caption")
        // Range reported at the end of "finger" must not swallow the following "with".
        val range = speakable.expandToWordRange(4, 11)
        assertEquals("finger–", speakable.text.substring(range.first, range.last + 1))
        // A range that starts on the dash anchors to the word after it.
        assertEquals(11 until 15, speakable.expandToWordRange(10, 11))
    }

    @Test
    fun `expandToWordRange keeps multi-word ranges that cross a dash`() {
        val speakable = identity("Press photograph—annotated with a circle")
        assertEquals(6 until 26, speakable.expandToWordRange(6, 26))
    }

    @Test
    fun `highlightWordRanges splits words joined by typographic dashes`() {
        assertEquals(
            listOf(0 until 5, 6 until 16, 17 until 26),
            "Press photograph—annotated".highlightWordRanges(),
        )
    }

    @Test
    fun `highlightWordRanges keeps hyphenated compounds together`() {
        assertEquals(listOf(0 until 6), "Ex-FTC".highlightWordRanges())
        assertEquals(listOf(0 until 11), "92-year-old".highlightWordRanges())
    }

    @Test
    fun `highlightWordRanges excludes quote marks and brackets around words`() {
        assertEquals(listOf(1 until 6, 8 until 13), "“Hello” world".highlightWordRanges())
        assertEquals(listOf(0 until 4, 6 until 19), "note (parenthetical)".highlightWordRanges())
    }

    @Test
    fun `highlightWordRanges keeps apostrophes inside words`() {
        assertEquals(listOf(0 until 5), "don't".highlightWordRanges())
        assertEquals(listOf(0 until 11), "rock’n’roll".highlightWordRanges())
    }

    @Test
    fun `expandToWordRange excludes quote marks around a word`() {
        val text = "He said “hello” to me"
        val speakable = identity(text)
        val start = text.indexOf("hello")
        val end = start + "hello".length

        assertEquals(start until end, speakable.expandToWordRange(start, end))
        // The engine may report the quotes as part of the token; they must not widen the highlight.
        assertEquals(start until end, speakable.expandToWordRange(start - 1, end + 1))
    }

    @Test
    fun `expandToWordRange excludes brackets around a word`() {
        val text = "note (parenthetical) now"
        val speakable = identity(text)
        val start = text.indexOf("parenthetical")
        val end = start + "parenthetical".length

        assertEquals(start until end, speakable.expandToWordRange(start, end))
        assertEquals(start until end, speakable.expandToWordRange(start - 1, end + 1))
    }

    @Test
    fun `expandToWordRange keeps apostrophes inside a word`() {
        val text = "I don't rock’n’roll"
        val speakable = identity(text)

        val dont = text.indexOf("don't")
        assertEquals(dont until dont + "don't".length, speakable.expandToWordRange(dont, dont + 3))

        val rock = text.indexOf("rock’n’roll")
        assertEquals(rock until rock + "rock’n’roll".length, speakable.expandToWordRange(rock, rock + 4))
    }

    @Test
    fun `expandToWordRange returns empty for an empty reported range`() {
        val speakable = identity("Hello world")
        assertTrue(speakable.expandToWordRange(0, 0).isEmpty())
    }

    @Test
    fun `expandToWordRange handles empty text`() {
        assertTrue(SpeakableText("").expandToWordRange(0, 0).isEmpty())
    }
}
