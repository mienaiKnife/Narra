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
import java.io.StringReader

class EnglishLtsGraphemeToPhonemeTest {
    private val g2p = EnglishLtsGraphemeToPhoneme()

    @Test
    fun `maps arpabet to the shared lexicon phone inventory`() {
        assertEquals("b ˈ æ l ˈ ɑː d ʒ i", g2p.phonemize("Balaji"))
        assertEquals("k w ˈ ɑː n t ə z ˈ e ɪ ʃ ə n", g2p.phonemize("quantization"))
        assertEquals("θ ɹ", g2p.phonemize("through"))
    }

    @Test
    fun `maps ax to schwa`() {
        assertEquals("n ˈ ɛ ɹ ɹ ə", g2p.phonemize("narra"))
    }

    @Test
    fun `lowercases the input`() {
        assertEquals(g2p.phonemize("balaji"), g2p.phonemize("BALAJI"))
    }

    @Test
    fun `rejects input the rules cannot cover`() {
        assertNull(g2p.phonemize(""))
        assertNull(g2p.phonemize("café"))
        assertNull(g2p.phonemize("hello!"))
        assertNull(g2p.phonemize("Balaji's"))
    }

    @Test
    fun `synthetic table proves the schwa mapping`() {
        val rules = StringReader(
            """
            TOTAL 3
            INDEX 0 a
            STATE 3 # 1 2
            PHONE ax
            PHONE epsilon
            """.trimIndent(),
        ).buffered().use { LtsRules.parse(it) }

        assertEquals("ə", EnglishLtsGraphemeToPhoneme(rules).phonemize("a"))
    }
}
