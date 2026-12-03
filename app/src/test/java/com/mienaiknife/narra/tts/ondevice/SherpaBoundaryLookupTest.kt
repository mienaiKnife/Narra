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
import org.junit.Test

/** The progress monitor looks up the current word on every tick, so it binary searches. */
class SherpaBoundaryLookupTest {
    private val boundaries = listOf(
        SherpaTtsEngine.WordBoundary(0, 5, 100, 200),
        SherpaTtsEngine.WordBoundary(6, 11, 200, 300),
        SherpaTtsEngine.WordBoundary(12, 17, 300, 400),
    )

    @Test
    fun `no word has started before the first boundary`() {
        assertNull(SherpaTtsEngine.lastStartedBoundary(boundaries, 99))
        assertNull(SherpaTtsEngine.lastStartedBoundary(emptyList(), 0))
    }

    @Test
    fun `a head exactly on a start selects that boundary`() {
        assertEquals(boundaries[0], SherpaTtsEngine.lastStartedBoundary(boundaries, 100))
        assertEquals(boundaries[1], SherpaTtsEngine.lastStartedBoundary(boundaries, 200))
        assertEquals(boundaries[2], SherpaTtsEngine.lastStartedBoundary(boundaries, 300))
    }

    @Test
    fun `a head inside or past a word selects the word that started last`() {
        assertEquals(boundaries[0], SherpaTtsEngine.lastStartedBoundary(boundaries, 150))
        assertEquals(boundaries[0], SherpaTtsEngine.lastStartedBoundary(boundaries, 199))
        assertEquals(boundaries[1], SherpaTtsEngine.lastStartedBoundary(boundaries, 299))
        assertEquals(boundaries[2], SherpaTtsEngine.lastStartedBoundary(boundaries, 10_000))
    }

    @Test
    fun `repeated start samples select the last of the run`() {
        val repeated = listOf(
            SherpaTtsEngine.WordBoundary(0, 1, 50, 60),
            SherpaTtsEngine.WordBoundary(1, 2, 50, 70),
            SherpaTtsEngine.WordBoundary(2, 3, 90, 100),
        )

        assertEquals(repeated[1], SherpaTtsEngine.lastStartedBoundary(repeated, 50))
        assertEquals(repeated[1], SherpaTtsEngine.lastStartedBoundary(repeated, 89))
        assertEquals(repeated[2], SherpaTtsEngine.lastStartedBoundary(repeated, 90))
    }

    @Test
    fun `binary search agrees with the linear scan it replaced`() {
        val many = (0 until 100).map { index ->
            SherpaTtsEngine.WordBoundary(index, index + 1, index * 37, index * 37 + 30)
        }

        for (head in -1L..3710L) {
            val expected = many.lastOrNull { head >= it.startSample.toLong() }
            assertEquals(expected, SherpaTtsEngine.lastStartedBoundary(many, head))
        }
    }
}
