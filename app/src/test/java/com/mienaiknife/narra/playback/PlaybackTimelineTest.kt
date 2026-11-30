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
package com.mienaiknife.narra.playback

import com.mienaiknife.narra.domain.models.isHighlightWordSeparator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Pure-JVM tests for the playback position estimate and the bounded paragraph look-ahead window.
 * Neither type touches the Android framework, so these run without Robolectric.
 */
class PlaybackTimelineTest {

    private val paragraph = "one two three four five six seven eight nine ten"

    /** Ten paragraphs of ten words each: every paragraph is [ESTIMATED_MS_PER_WORD] * 10 long. */
    private fun tenParagraphs(): List<String> = List(10) { paragraph }

    @Test
    fun `word count ignores separators`() {
        assertEquals(10, estimateWordCount(paragraph))
        assertEquals(2, estimateWordCount("photograph—annotated"))
        assertEquals(0, estimateWordCount("   "))
    }

    @Test
    fun `paragraph duration uses the word pace with a floor`() {
        // Ten words at 400 ms per word.
        assertEquals(4000L, estimateParagraphDurationMs(paragraph))
        // An empty paragraph must still own a slice of the timeline.
        assertEquals(MIN_PARAGRAPH_ESTIMATE_MS, estimateParagraphDurationMs(""))
    }

    @Test
    fun `duration and position use the same unit`() {
        val timeline = PlaybackTimeline(tenParagraphs())

        assertEquals(10 * 4000L, timeline.totalDurationMs)
        assertEquals(0L, timeline.positionMs(0, 0))
        assertEquals(8_000L, timeline.positionMs(2, 0))
        // The end of the last paragraph is the reported duration: a progress ratio of 1.
        assertEquals(timeline.totalDurationMs, timeline.positionMs(9, paragraph.length))
        assertEquals(0L, PlaybackTimeline(emptyList()).totalDurationMs)
        assertEquals(0L, PlaybackTimeline(emptyList()).positionMs(0, 0))
    }

    @Test
    fun `position is monotonic and bounded`() {
        val timeline = PlaybackTimeline(tenParagraphs())
        var previous = -1L
        for (index in 0 until 10) {
            for (offset in 0..paragraph.length step 7) {
                val position = timeline.positionMs(index, offset)
                assertTrue("position must not decrease", position >= previous)
                assertTrue("position must stay inside the duration", position <= timeline.totalDurationMs)
                previous = position
            }
        }
        // Out-of-range offsets and paragraph indices are clamped, never negative or past the end.
        assertEquals(0L, timeline.positionMs(-3, -10))
        assertEquals(0L, timeline.positionMs(99, 999))
    }

    @Test
    fun `fast forward thirty seconds advances about thirty seconds of speech`() {
        val timeline = PlaybackTimeline(tenParagraphs())
        val from = timeline.positionMs(2, 0)
        val location = timeline.locate(from + 30_000L)

        // 8 s + 30 s = 38 s lands in the tenth 4 s paragraph, halfway through it.
        assertEquals(9, location.paragraphIndex)
        val landedAt = timeline.positionMs(location.paragraphIndex, location.charOffset)
        assertTrue(
            "expected ~30 s of movement but moved ${landedAt - from} ms",
            abs((landedAt - from) - 30_000L) <= 2_000L,
        )
    }

    @Test
    fun `rewind ten seconds goes back about ten seconds of speech`() {
        val timeline = PlaybackTimeline(tenParagraphs())
        val from = timeline.positionMs(5, 0)
        val location = timeline.locate(from - 10_000L)

        // 20 s - 10 s = 10 s, which is 2 s into the third 4 s paragraph: half way through it,
        // word-aligned at "six" (a rewind lands inside a paragraph, not at its start).
        assertEquals(2, location.paragraphIndex)
        assertEquals(paragraph.indexOf("six"), location.charOffset)
        assertEquals(10_000L, timeline.positionMs(location.paragraphIndex, location.charOffset))
    }

    @Test
    fun `locate snaps a mid-word position back to the word start`() {
        val timeline = PlaybackTimeline(tenParagraphs())
        // 35 s lands at character 36 of the ninth 4 s paragraph: inside "eight" (34..38).
        val location = timeline.locate(35_000L)

        assertEquals(8, location.paragraphIndex)
        assertEquals("eight", paragraph.substring(location.charOffset, location.charOffset + 5))
        assertFalse(paragraph[location.charOffset].isHighlightWordSeparator())
        assertTrue(
            location.charOffset == 0 || paragraph[location.charOffset - 1].isHighlightWordSeparator(),
        )
    }

    @Test
    fun `locate clamps before the first and past the last paragraph`() {
        val timeline = PlaybackTimeline(tenParagraphs())

        assertEquals(TimelineLocation(0, 0), timeline.locate(-1L))
        assertEquals(TimelineLocation(0, 0), timeline.locate(Long.MIN_VALUE))

        val pastEnd = timeline.locate(Long.MAX_VALUE)
        assertEquals(9, pastEnd.paragraphIndex)
        assertEquals("ten", paragraph.substring(pastEnd.charOffset, pastEnd.charOffset + 3))
    }

    @Test
    fun `locate survives empty paragraphs`() {
        val timeline = PlaybackTimeline(listOf("", "word here", ""))

        assertEquals(0L, timeline.positionMs(0, 0))
        // An empty paragraph still owns a minimum slice, so the timeline stays monotonic.
        assertEquals(1600L, timeline.totalDurationMs)
        val location = timeline.locate(MIN_PARAGRAPH_ESTIMATE_MS + 1)
        assertEquals(1, location.paragraphIndex)
        assertEquals(0, location.charOffset)
    }

    @Test
    fun `snapToWordStart handles every offset`() {
        val text = "  alpha-beta  gamma "

        assertEquals(2, snapToWordStart(text, 0))
        assertEquals(2, snapToWordStart(text, 2))
        // Mid-word offsets walk back to the start of that word.
        assertEquals(2, snapToWordStart(text, 5))
        assertEquals(14, snapToWordStart(text, 16))
        // An offset on a separator moves forward to the next word.
        assertEquals(2, snapToWordStart(text, 1))
        // Past the end snaps back into the last word rather than returning text.length.
        assertEquals(14, snapToWordStart(text, text.length))
        assertEquals(14, snapToWordStart(text, Int.MAX_VALUE))
        assertEquals(0, snapToWordStart("", 4))
    }
}
