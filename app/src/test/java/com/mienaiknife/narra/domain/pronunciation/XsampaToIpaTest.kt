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
package com.mienaiknife.narra.domain.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XsampaToIpaTest {
    private fun success(input: String): XsampaToIpa.Result.Success {
        val result = XsampaToIpa.convert(input)
        assertTrue("expected success for \"$input\" but was $result", result is XsampaToIpa.Result.Success)
        return result as XsampaToIpa.Result.Success
    }

    private fun failure(input: String): XsampaToIpa.Result.Failure {
        val result = XsampaToIpa.convert(input)
        assertTrue("expected failure for \"$input\" but was $result", result is XsampaToIpa.Result.Failure)
        return result as XsampaToIpa.Result.Failure
    }

    @Test
    fun `consonants map to IPA including script g and approximant r`() {
        val consonants = mapOf(
            "p" to "p",
            "b" to "b",
            "t" to "t",
            "d" to "d",
            "k" to "k",
            "g" to "ɡ",
            "f" to "f",
            "v" to "v",
            "T" to "θ",
            "D" to "ð",
            "s" to "s",
            "z" to "z",
            "S" to "ʃ",
            "Z" to "ʒ",
            "h" to "h",
            "m" to "m",
            "n" to "n",
            "N" to "ŋ",
            "l" to "l",
            "r\\" to "ɹ",
            "w" to "w",
            "j" to "j",
        )

        for ((symbol, ipa) in consonants) {
            assertEquals(symbol, ipa, success(symbol).ipa)
            assertEquals(symbol, listOf(ipa), success(symbol).phones)
        }
    }

    @Test
    fun `plain r is accepted as an English alias for the approximant`() {
        assertEquals("ɹ", success("r").ipa)
        assertEquals("ɹ", success("r\\").ipa)
    }

    @Test
    fun `vowels and length marks map to the lexicon IPA inventory`() {
        assertEquals("i", success("i").ipa)
        assertEquals("iː", success("i:").ipa)
        assertEquals("ɪ", success("I").ipa)
        assertEquals("e", success("e").ipa)
        assertEquals("ɛ", success("E").ipa)
        assertEquals("æ", success("{").ipa)
        assertEquals("ʌ", success("V").ipa)
        assertEquals("ə", success("@").ipa)
        assertEquals("ɜ", success("3").ipa)
        assertEquals("ɜː", success("3:").ipa)
        assertEquals("ɑ", success("A").ipa)
        assertEquals("ɑː", success("A:").ipa)
        assertEquals("ɒ", success("Q").ipa)
        assertEquals("ɔ", success("O").ipa)
        assertEquals("ɔː", success("O:").ipa)
        assertEquals("ʊ", success("U").ipa)
        assertEquals("u", success("u").ipa)
        assertEquals("uː", success("u:").ipa)
        assertEquals("o", success("o").ipa)
        assertEquals("a", success("a").ipa)
    }

    @Test
    fun `rhoticity maps to the lexicon r-colored vowels`() {
        assertEquals("ɚ", success("@`").ipa)
        assertEquals("ɜː", success("3`").ipa)
        assertEquals("ɜː", success("3:`").ipa)
    }

    @Test
    fun `diphthongs and affricates are symbol sequences`() {
        assertEquals("e ɪ", success("eI").ipa)
        assertEquals("a ɪ", success("aI").ipa)
        assertEquals("a ʊ", success("aU").ipa)
        assertEquals("ɔ ɪ", success("OI").ipa)
        assertEquals("o ʊ", success("oU").ipa)
        assertEquals("ə ʊ", success("@U").ipa)
        assertEquals("ɪ ə", success("I@").ipa)
        assertEquals("t ʃ", success("tS").ipa)
        assertEquals("d ʒ", success("dZ").ipa)
    }

    @Test
    fun `stress marks apply to the next vowel, including after an onset`() {
        assertEquals("n ˈ ɑː ɹ ə", success("\"nA:r\\@").ipa)
        assertEquals("n ˌ ɑː ɹ ə", success("%nA:r\\@").ipa)
        assertEquals("n ˈ ɑː ɹ ə", success("n\"A:r\\@").ipa)
        assertEquals("k ˈ æ t", success("\"k{t").ipa)
        assertEquals("m ˈ a ɪ", success("\"maI").ipa)
        assertEquals(listOf("m", "ˈ a", "ɪ"), success("\"maI").phones)
    }

    @Test
    fun `spaces and syllable dots are ignored`() {
        val expected = "n ˈ ɑː ɹ ə"
        val inputs = listOf(
            "\"nA:r\\@",
            "\" n A: r\\ @",
            "  \"nA: . r\\@  ",
            "\n\"nA:\tr\\@\n",
        )

        for (input in inputs) {
            assertEquals(input, expected, success(input).ipa)
        }
    }

    @Test
    fun `realistic words convert through the whole pipeline`() {
        assertEquals("n ˈ ɑː ɹ ə", success("\"nA:r\\@").ipa)
        assertEquals("w ˈ ɔː t ə", success("\"wO:t@").ipa)
        assertEquals("h ə l ˈ o ʊ", success("h@\"loU").ipa)
        assertEquals("w ˈ ɜː l d", success("\"w3:ld").ipa)
        assertEquals("k ˈ ɑː l d i", success("\"kA:ldi").ipa)
    }

    @Test
    fun `empty and blank input is rejected as EMPTY`() {
        val inputs = listOf("", " ", "   ", "\t", "\n", "\r\n", " . ")

        for (input in inputs) {
            val result = failure(input)
            assertEquals(input, XsampaToIpa.Error.EMPTY, result.reason)
            assertNull(input, result.token)
        }
    }

    @Test
    fun `symbols outside the English set are rejected with the offending character`() {
        val inputs = mapOf(
            "2" to "2",
            "6" to "6",
            "x" to "x",
            "_" to "_",
            "?" to "?",
            "\\" to "\\",
            "h2loU" to "2",
            "k_t" to "_",
        )

        for ((input, token) in inputs) {
            val result = failure(input)
            assertEquals(input, XsampaToIpa.Error.UNKNOWN_SYMBOL, result.reason)
            assertEquals(input, token, result.token)
        }
    }

    @Test
    fun `stress without a following vowel is rejected`() {
        val inputs = mapOf(
            "\"" to "\"",
            "%" to "%",
            "\"k" to "\"",
            "%t" to "%",
            "\"k\"t" to "\"",
        )

        for ((input, token) in inputs) {
            val result = failure(input)
            assertEquals(input, XsampaToIpa.Error.STRESS_WITHOUT_VOWEL, result.reason)
            assertEquals(input, token, result.token)
        }
    }

    @Test
    fun `at most MAX_TOKENS symbols are accepted`() {
        val atLimit = "k".repeat(XsampaToIpa.MAX_TOKENS)
        assertEquals(XsampaToIpa.MAX_TOKENS, success(atLimit).phones.size)

        val overLimit = "k".repeat(XsampaToIpa.MAX_TOKENS + 1)
        val result = failure(overLimit)
        assertEquals(XsampaToIpa.Error.TOO_MANY_SYMBOLS, result.reason)
        assertNull(result.token)
    }

    @Test
    fun `phones use the IPA inventory instead of ASCII stand-ins`() {
        assertFalse(success("g").phones.contains("g"))
        assertFalse(success("r\\").phones.contains("r"))
        assertEquals("ɡ", success("g").ipa)
        assertEquals("ɹ", success("r\\").ipa)
        assertEquals("j", success("j").ipa)
        assertEquals("t ʃ", success("tS").ipa)
        assertEquals("d ʒ", success("dZ").ipa)
    }
}
