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
import org.junit.Test

/**
 * Tests for the bounded synthesis look-ahead: which paragraph indices are handed to the engine as
 * playback advances. A long article must never be enqueued in full, and no paragraph may be skipped.
 */
class ParagraphLookAheadTest {

    private val lookAhead = 2

    @Test
    fun `first window covers the played paragraph plus the look-ahead`() {
        val window = ParagraphLookAhead(paragraphCount = 10, lookAhead = lookAhead)

        window.onSpeak(0)
        assertEquals(1..2, window.pendingFrom(0))
        // Already full: nothing else may be enqueued for the same anchor.
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
        assertEquals(2, window.lastEnqueuedIndex)
    }

    @Test
    fun `window slides exactly one paragraph per advance and never skips or repeats`() {
        val window = ParagraphLookAhead(paragraphCount = 6, lookAhead = lookAhead)
        val enqueued = mutableListOf<Int>()

        window.onSpeak(0)
        enqueued += window.pendingFrom(0)
        assertEquals(listOf(1, 2), enqueued)

        for (anchor in 1 until 6) {
            enqueued += window.pendingFrom(anchor)
        }

        // Every paragraph after the first was enqueued exactly once, in order.
        assertEquals(listOf(1, 2, 3, 4, 5), enqueued)
        assertEquals(enqueued.distinct(), enqueued)
    }

    @Test
    fun `nothing is enqueued past the end of the article`() {
        val window = ParagraphLookAhead(paragraphCount = 3, lookAhead = lookAhead)

        window.onSpeak(0)
        assertEquals(1..2, window.pendingFrom(0))
        assertEquals(IntRange.EMPTY, window.pendingFrom(1))
        assertEquals(IntRange.EMPTY, window.pendingFrom(2))
        assertEquals(2, window.lastEnqueuedIndex)
    }

    @Test
    fun `the final paragraph finishing leaves the window empty`() {
        val window = ParagraphLookAhead(paragraphCount = 2, lookAhead = lookAhead)

        window.onSpeak(0)
        assertEquals(1..1, window.pendingFrom(0))
        // Playback reached the last paragraph: there is nothing left to prepare.
        assertEquals(IntRange.EMPTY, window.pendingFrom(1))
        assertEquals(1, window.lastEnqueuedIndex)
    }

    @Test
    fun `a forward jump resynchronizes instead of replaying finished paragraphs`() {
        val window = ParagraphLookAhead(paragraphCount = 12, lookAhead = lookAhead)

        window.onSpeak(0)
        window.pendingFrom(0)
        // A seek forward restarts the window at the new paragraph.
        window.onSpeak(8)
        assertEquals(9..10, window.pendingFrom(8))
        assertEquals(10, window.lastEnqueuedIndex)
    }

    @Test
    fun `an anchor ahead of the window catches up without duplicates`() {
        val window = ParagraphLookAhead(paragraphCount = 12, lookAhead = lookAhead)

        window.onSpeak(0)
        window.pendingFrom(0)
        // The engine can be further ahead than the window when a previous state update was missed.
        // The anchor itself is already playing, so only the two paragraphs after it are queued.
        assertEquals(8..9, window.pendingFrom(7))
    }

    @Test
    fun `empty article never enqueues`() {
        val window = ParagraphLookAhead(paragraphCount = 0, lookAhead = lookAhead)

        window.onSpeak(0)
        assertEquals(IntRange.EMPTY, window.pendingFrom(0))
    }
}
