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

import java.io.File

/**
 * The phone symbols a specific on-device model accepts, read from its `tokens.txt`.
 *
 * The shared lexicon and the letter-to-sound rules use the same broad IPA inventory, but each model
 * was exported with its own `tokens.txt`; a symbol missing there is skipped by the native frontend.
 * The pre-phonemized path filters every phone through this class so a sentence either uses only
 * symbols the model knows or falls back to the text path.
 */
internal class ModelPhoneInventory private constructor(
    private val symbols: Set<String>,
    private val codepoints: Set<Int>,
) {
    /**
     * Returns [phones] with unsupported symbols removed or replaced, or `null` when a whole phone is
     * unknown. Spaces are normalized to single separators; the caller adds the word boundaries.
     */
    fun sanitize(phones: String): String? {
        val tokens = phones.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        val accepted = ArrayList<String>(tokens.size)
        for (token in tokens) {
            val mapped = mapToken(token) ?: return null
            if (mapped.isNotEmpty()) accepted.add(mapped)
        }
        return accepted.joinToString(" ").ifEmpty { null }
    }

    /** Unicode code points of an already-sanitized phone string, including its spaces. */
    fun toCodepoints(phones: String): IntArray {
        var count = 0
        var index = 0
        val result = IntArray(phones.length)
        while (index < phones.length) {
            val codePoint = phones.codePointAt(index)
            result[count++] = codePoint
            index += Character.charCount(codePoint)
        }
        return result.copyOf(count)
    }

    /** Whether [symbol] is in the model's token table, directly or as a sequence of its code points. */
    fun accepts(symbol: String): Boolean {
        if (symbol.isEmpty()) return false
        if (symbol in symbols) return true
        var index = 0
        while (index < symbol.length) {
            val codePoint = symbol.codePointAt(index)
            if (codePoint !in codepoints) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    private fun mapToken(token: String): String? {
        if (accepts(token)) return token
        if (token in DROPPABLE_MARKS) return ""
        val stripped = token.filterNot { it.toString() in DROPPABLE_MARKS }
        if (stripped != token && stripped.isNotEmpty() && accepts(stripped)) return stripped
        val fallback = FALLBACKS[token] ?: return null
        return fallback.takeIf { it.isEmpty() || accepts(it) }
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")

        /**
         * Marks that only affect stress or length. Dropping one is better than abandoning the whole
         * sentence when a model's inventory does not include it.
         */
        private val DROPPABLE_MARKS = setOf("ˈ", "ˌ", "ː")

        /**
         * Small symbol differences between the shared lexicon and some model exports. Keys are the
         * lexicon/ARPAbet-to-IPA symbols; values are what those models use instead.
         */
        private val FALLBACKS = mapOf(
            "ɡ" to "g",
            "ɹ" to "r",
            "ᵻ" to "ɪ",
            "ᵊ" to "ə",
            "ɚ" to "ə",
        )

        /** Loads a model's `tokens.txt`, or `null` when it is missing or empty. */
        fun load(file: File): ModelPhoneInventory? {
            if (!file.isFile || file.length() == 0L) return null

            val symbols = HashSet<String>()
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val parts = trimmed.split(WHITESPACE)
                    // A one-column numeric line is the space token in some Piper vocabularies.
                    val symbol = if (parts.size == 1 && parts[0].toIntOrNull() != null) {
                        " "
                    } else {
                        parts[0]
                    }
                    symbols.add(symbol)
                }
            }
            return fromSymbols(symbols)
        }

        /** Builds an inventory without a file; used by tests. */
        internal fun fromSymbols(symbols: Collection<String>): ModelPhoneInventory {
            val symbolSet = symbols.toHashSet()
            val codepoints = HashSet<Int>()
            for (symbol in symbolSet) {
                var index = 0
                while (index < symbol.length) {
                    val codePoint = symbol.codePointAt(index)
                    codepoints.add(codePoint)
                    index += Character.charCount(codePoint)
                }
            }
            return ModelPhoneInventory(symbolSet, codepoints)
        }
    }
}
