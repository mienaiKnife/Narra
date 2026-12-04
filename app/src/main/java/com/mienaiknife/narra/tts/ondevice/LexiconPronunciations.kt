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

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Arrays

/**
 * Phone lookup over the merged Sherpa-ONNX lexicon.
 *
 * [LexiconIndex] answers "is this word known"; this class answers "what does it sound like". It is
 * used by the pre-phonemized synthesis path, where the engine needs the phones of every known word
 * in a sentence, not just the unknown ones.
 *
 * The 168k single-word entries are stored as sorted 64-bit hashes plus a compact UTF-8 pool of phone
 * strings (roughly 5–8 MB), not as a `HashMap<String, String>`, which would cost several times that.
 * The last duplicate key wins, matching the native `ParseLexiconFile` map assignment, so a user
 * override appended by `LexiconPatcher` replaces the base pronunciation.
 *
 * A hash collision can return another word's phones. With 2^64 hash space and ~168k keys the
 * expected collision count is below 10^-9; the membership index already accepts the same trade-off.
 */
internal class LexiconPronunciations private constructor(
    private val keys: LongArray,
    private val phoneOffsets: IntArray,
    private val phoneLengths: IntArray,
    private val phonePool: ByteArray,
    private val phrases: Map<String, String>,
    /** Longest multi-word entry, used to bound the planner's phrase lookahead. */
    val maxPhraseWords: Int,
) {
    /** Phones for a single-word entry, or `null` when the word is not a single-word key. */
    fun singleWordPhones(word: String): String? {
        val key = LexiconIndex.normalizeKey(word)
        if (key.isEmpty() || key.any { it.isWhitespace() }) return null
        val index = Arrays.binarySearch(keys, LexiconIndex.hashOf(key))
        if (index < 0) return null
        val offset = phoneOffsets[index]
        if (offset < 0) return null
        return String(phonePool, offset, phoneLengths[index], Charsets.UTF_8)
    }

    /** Phones for a multi-word entry, or `null` when the sequence is not a phrase entry. */
    fun phrasePhones(words: List<String>): String? {
        if (words.size < 2) return null
        val normalized = words.map { LexiconIndex.normalizeKey(it) }
        if (normalized.any { it.isEmpty() || it.any { char -> char.isWhitespace() } }) return null
        return phrases[normalized.joinToString(" ")]
    }

    companion object {
        private const val KEY_SEPARATOR = "||"
        private val WHITESPACE = Regex("\\s+")

        private data class Entry(
            val key: String,
            val phones: String,
        )

        private data class CachedLoad(
            val path: String,
            val lastModified: Long,
            val length: Long,
            val pronunciations: LexiconPronunciations,
        )

        @Volatile
        private var cachedLoad: CachedLoad? = null

        /**
         * Loads [file], reusing the previous result when the path, size and modified time match.
         * A settings slider reinitializes the engine; without the cache that would re-read and
         * re-hash the same 6 MB file for every change.
         *
         * [knownKeys] lets the caller pass the already-built `LexiconIndex` hashes, which saves a
         * full read and hash pass. They must be the sorted distinct single-word keys of the same
         * file; when omitted, [load] builds them itself.
         */
        fun load(file: File, knownKeys: LongArray? = null): LexiconPronunciations {
            val length = if (file.isFile) file.length() else 0L
            if (length == 0L) {
                throw IOException("Pronunciation lexicon is missing or empty: ${file.absolutePath}")
            }
            val lastModified = file.lastModified()
            val path = file.path
            cachedLoad?.let { cached ->
                if (cached.path == path && cached.lastModified == lastModified && cached.length == length) {
                    return cached.pronunciations
                }
            }

            val keys = knownKeys ?: readKeys(file)
            val offsets = IntArray(keys.size) { -1 }
            val lengths = IntArray(keys.size)
            val pool = ByteArrayOutputStream()
            val phrases = HashMap<String, String>()
            var maxPhraseWords = 1
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val entry = parseLine(line) ?: continue
                    if (entry.key.any { it.isWhitespace() }) {
                        phrases[entry.key] = entry.phones
                        maxPhraseWords = maxOf(maxPhraseWords, entry.key.count { it == ' ' } + 1)
                        continue
                    }
                    val index = Arrays.binarySearch(keys, LexiconIndex.hashOf(entry.key))
                    if (index < 0) continue
                    val bytes = entry.phones.toByteArray(Charsets.UTF_8)
                    offsets[index] = pool.size()
                    lengths[index] = bytes.size
                    pool.write(bytes)
                }
            }

            val pronunciations = LexiconPronunciations(
                keys = keys,
                phoneOffsets = offsets,
                phoneLengths = lengths,
                phonePool = pool.toByteArray(),
                phrases = phrases,
                maxPhraseWords = maxPhraseWords,
            )
            cachedLoad = CachedLoad(path, lastModified, length, pronunciations)
            return pronunciations
        }

        private fun readKeys(file: File): LongArray {
            val keys = LongArrayBuilder()
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val entry = parseLine(line) ?: continue
                    if (entry.key.any { it.isWhitespace() }) continue
                    keys.add(LexiconIndex.hashOf(entry.key))
                }
            }
            return keys.toSortedDistinctArray()
        }

        /** Drops the cached lookup so a test observes a fresh load. */
        internal fun clearCacheForTest() {
            cachedLoad = null
        }

        private fun parseLine(line: String): Entry? {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
            val separator = trimmed.indexOf(KEY_SEPARATOR)
            if (separator <= 0) return null

            val rawKey = LexiconIndex.normalizeKey(trimmed.substring(0, separator))
            if (rawKey.isEmpty()) return null
            val key = if (rawKey.any { it.isWhitespace() }) {
                rawKey.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")
            } else {
                rawKey
            }
            val phones = trimmed.substring(separator + KEY_SEPARATOR.length).trim()
            if (phones.isEmpty()) return null
            return Entry(key, phones.split(WHITESPACE).joinToString(" "))
        }

        /** Growable [LongArray] so loading does not box ~168k keys. */
        private class LongArrayBuilder(initialCapacity: Int = 1024) {
            private var values = LongArray(initialCapacity)
            private var size = 0

            fun add(value: Long) {
                if (size == values.size) values = values.copyOf(size * 2)
                values[size++] = value
            }

            fun toSortedDistinctArray(): LongArray {
                val sorted = values.copyOf(size)
                sorted.sort()
                var unique = 0
                for (index in sorted.indices) {
                    if (index == 0 || sorted[index] != sorted[index - 1]) {
                        sorted[unique++] = sorted[index]
                    }
                }
                return sorted.copyOf(unique)
            }
        }
    }
}
