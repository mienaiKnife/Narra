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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class LtsRulesTest {
    @Test
    fun `synthetic table follows a context decision`() {
        val rules = parse(
            """
            TOTAL 4
            INDEX 0 a
            STATE 3 # 1 2
            PHONE ah
            PHONE epsilon
            INDEX 3 b
            PHONE epsilon
            """.trimIndent(),
        )

        assertEquals(listOf("ah"), rules.phonemize("a"))
        assertTrue(rules.phonemize("b").isEmpty())
    }

    @Test
    fun `bundled table pronounces a name`() {
        assertEquals(
            listOf("b", "ae1", "l", "aa1", "jh", "iy"),
            LtsRules.default().phonemize("balaji"),
        )
    }

    @Test
    fun `bundled table emits schwa for unstressed syllables`() {
        assertEquals(
            listOf("n", "eh1", "r", "r", "ax"),
            LtsRules.default().phonemize("narra"),
        )
    }

    @Test
    fun `bundled table drops silent letters`() {
        assertEquals(
            listOf("n", "ay1", "t"),
            LtsRules.default().phonemize("knight"),
        )
    }

    @Test
    fun `non ascii input has no phones`() {
        assertTrue(LtsRules.default().phonemize("Balaji").isEmpty())
        assertTrue(LtsRules.default().phonemize("balaji!").isEmpty())
        assertTrue(LtsRules.default().phonemize("café").isEmpty())
    }

    private fun parse(table: String): LtsRules = StringReader(table).buffered().use { LtsRules.parse(it) }
}
