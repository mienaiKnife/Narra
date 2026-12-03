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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the bounded synthesis look-ahead: which paragraph indices are handed to the engine as
 * playback advances. A long article must never be enqueued in full, the window must hold enough
 * estimated audio that a run of short paragraphs cannot drain it, and no paragraph may be skipped.
 */
class ParagraphLookAheadTest {

    private val lookAheadMs = 30_000L
    private val maxParagraphs = 16

    private fun window(vararg durationsMs: Long): ParagraphLookAhead = ParagraphLookAhead(
        paragraphDurationsMs = durationsMs.toList().toLongArray(),
        lookAheadMs = lookAheadMs,
        maxParagraphs = maxParagraphs,
    )

    @Test
    fun `the first window fills with estimated audio time`() {
        val window = window(5_000, 5_000, 5_000, 5_000, 5_000, 5_000, 5_000, 5_000)

        window.onSpeak(0)
        // Six five-second paragraphs are needed before 30 s of speech is queued.
        assertEquals(1..6, window.pendingFrom(0))
        // Already full: nothing else may be enqueued for the same anchor.
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
        assertEquals(6, window.lastEnqueuedIndex)
    }

    @Test
    fun `short paragraphs keep the window deep enough for a following long paragraph`() {
        // The reported case: a heading, a two-word label, a blank list marker, then a long post.
        // A count-based window of two used to drain before the long paragraph was ever requested.
        val window = window(1_000, 1_000, 400, 15_000, 1_000)
        window.onSpeak(0)

        assertEquals(1..4, window.pendingFrom(0))
        assertTrue(window.lastEnqueuedIndex >= 4)
    }

    @Test
    fun `a single very long paragraph is queued on its own`() {
        val window = window(1_000, 600_000, 1_000)

        window.onSpeak(0)
        assertEquals(1..1, window.pendingFrom(0))
        // The window already holds more than its target; nothing else is added.
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
    }

    @Test
    fun `window slides exactly one paragraph per advance and never skips or repeats`() {
        val window = window(*LongArray(8) { 5_000 })
        val enqueued = mutableListOf<Int>()

        window.onSpeak(0)
        enqueued += window.pendingFrom(0)
        assertEquals((1..6).toList(), enqueued)

        for (anchor in 1 until 8) {
            enqueued += window.pendingFrom(anchor)
        }

        // Every paragraph after the first was enqueued exactly once, in order.
        assertEquals((1..7).toList(), enqueued)
        assertEquals(enqueued.distinct(), enqueued)
    }

    @Test
    fun `the count cap bounds a run of tiny paragraphs`() {
        val window = ParagraphLookAhead(
            paragraphDurationsMs = LongArray(100) { 400 },
            lookAheadMs = lookAheadMs,
            maxParagraphs = 12,
        )

        window.onSpeak(0)
        assertEquals((1..12).toList(), window.pendingFrom(0).toList())
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
    }

    @Test
    fun `nothing is enqueued past the end of the article`() {
        val window = window(1_000, 1_000, 1_000)

        window.onSpeak(0)
        assertEquals(1..2, window.pendingFrom(0))
        assertEquals(IntRange.EMPTY, window.pendingFrom(1))
        assertEquals(IntRange.EMPTY, window.pendingFrom(2))
        assertEquals(2, window.lastEnqueuedIndex)
    }

    @Test
    fun `a forward jump resynchronizes instead of replaying finished paragraphs`() {
        val window = window(*LongArray(12) { 5_000 })

        window.onSpeak(0)
        assertEquals(1..6, window.pendingFrom(0))
        // A seek forward past the window restarts it at the new paragraph.
        window.onSpeak(10)
        assertEquals(11..11, window.pendingFrom(10))
        assertEquals(11, window.lastEnqueuedIndex)
    }

    @Test
    fun `an anchor ahead of the window catches up without duplicates`() {
        val window = window(*LongArray(12) { 5_000 })

        window.onSpeak(0)
        assertEquals(1..6, window.pendingFrom(0))
        // The engine can be further ahead than the window when a previous state update was missed.
        // The anchor itself is already playing, so only paragraphs after it are queued.
        val range = window.pendingFrom(7)
        assertTrue(range.first > 7)
        assertEquals(8..11, range)
    }

    @Test
    fun `empty article never enqueues`() {
        val window = window()

        window.onSpeak(0)
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
    }
}
