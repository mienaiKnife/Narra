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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModelPhoneInventoryTest {
    private val inventory = ModelPhoneInventory.fromSymbols(
        listOf("h", "ə", "l", "ˈ", "o", "ʊ", "r", "t", "ʃ", "s", "ɑ"),
    )

    @Test
    fun `known phones are kept`() {
        assertEquals("h ə l ˈ o ʊ", inventory.sanitize("h ə l ˈ o ʊ"))
        assertTrue(inventory.accepts("h"))
        assertTrue(inventory.accepts("t"))
        assertTrue(inventory.accepts("ʃ"))
    }

    @Test
    fun `unknown phone rejects the sentence`() {
        assertNull(inventory.sanitize("h z"))
        assertFalse(inventory.accepts("z"))
    }

    @Test
    fun `fallback symbols are applied`() {
        assertEquals("r", inventory.sanitize("ɹ"))
    }

    @Test
    fun `unsupported stress and length marks are dropped`() {
        assertEquals("o", inventory.sanitize("o ː"))
        assertEquals("ɑ", inventory.sanitize("ɑː"))
    }

    @Test
    fun `code points include separators`() {
        assertArrayEquals(
            intArrayOf('h'.code, ' '.code, 0x259),
            inventory.toCodepoints("h ə"),
        )
    }

    @Test
    fun `loads a tokens file including the numeric space line`() {
        val file = File.createTempFile("tokens", ".txt")
        try {
            file.writeText(
                """
                h 0
                ə 1
                2
                """.trimIndent(),
            )
            val loaded = ModelPhoneInventory.load(file)
            assertTrue(loaded!!.accepts("h"))
            assertTrue(loaded.accepts(" "))
            assertEquals("h ə", loaded.sanitize("h ə"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `missing tokens file yields no inventory`() {
        val missing = File.createTempFile("missing-tokens", ".txt").apply { delete() }
        assertNull(ModelPhoneInventory.load(missing))
    }
}
