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

import java.io.BufferedReader

/**
 * The CMU6 letter-to-sound (LTS) decision tree used by Flite and FreeTTS.
 *
 * The table maps each letter to a decision tree. A tree compares a fixed-width context window around
 * the current letter, with `#` marking the word boundaries, then ends in a phone or in `epsilon`
 * for a silent letter. The output is ARPAbet, not the IPA the lexicon uses;
 * [EnglishLtsGraphemeToPhoneme] does the conversion.
 *
 * The bundled table is the BSD-licensed `cmulex_lts.txt` from FreeTTS (261 KB, 13,100 states). The
 * evaluator is a Kotlin port of FreeTTS's `LetterToSoundImpl` (Copyright 1999-2001 Carnegie Mellon
 * University, 2001 Sun Microsystems; BSD-style). It is parsed once and shared, because it is
 * immutable and the parse allocates one small object per state.
 */
internal class LtsRules private constructor(
    private val letterStart: IntArray,
    private val states: Array<State>,
) {
    private sealed interface State {
        class Decision(
            val windowIndex: Int,
            val character: Char,
            val ifTrue: Int,
            val ifFalse: Int,
        ) : State

        class Final(val phones: List<String>) : State
    }

    /**
     * ARPAbet phones for [word], or an empty list when there is nothing to pronounce.
     *
     * A word that contains a character outside `a`-`z` returns an empty list: the table only covers
     * ASCII English, and callers are expected to normalize and split the word first.
     */
    fun phonemize(word: String): List<String> {
        if (word.isEmpty() || word.any { it !in 'a'..'z' }) return emptyList()

        // Same padding as FreeTTS: three placeholders and a word boundary on each side.
        val padded = StringBuilder(word.length + PADDING_LENGTH)
        padded.append(PADDING_PREFIX)
        padded.append(word)
        padded.append(PADDING_SUFFIX)

        val window = CharArray(WINDOW_SIZE * 2)
        val phones = ArrayList<String>(word.length * 2)
        for (position in word.indices) {
            for (index in 0 until WINDOW_SIZE) {
                window[index] = padded[position + index]
                window[index + WINDOW_SIZE] = padded[position + 1 + WINDOW_SIZE + index]
            }

            val start = letterStart[word[position] - 'a']
            if (start < 0) continue

            var state = states[start]
            var steps = 0
            while (state is State.Decision) {
                check(++steps <= MAX_DECISION_STEPS) { "LTS decision tree contains a cycle" }
                val next = if (window[state.windowIndex] == state.character) {
                    state.ifTrue
                } else {
                    state.ifFalse
                }
                require(next in states.indices) { "LTS state $next is out of range" }
                state = states[next]
            }
            phones.addAll((state as State.Final).phones)
        }
        return phones
    }

    companion object {
        /** Three placeholders plus a word boundary on each side of the word. */
        private const val WINDOW_SIZE = 4
        private const val PADDING_PREFIX = "000#"
        private const val PADDING_SUFFIX = "#000"
        private const val PADDING_LENGTH = 8

        /** Defensive bound for a malformed table; the real trees are much shallower. */
        private const val MAX_DECISION_STEPS = 64

        private const val RESOURCE = "/com/mienaiknife/narra/tts/ondevice/lts-en-us.txt"

        private val defaultRules: LtsRules by lazy { loadDefault() }

        /** The bundled table, parsed on first use. */
        fun default(): LtsRules = defaultRules

        private fun loadDefault(): LtsRules {
            val stream = LtsRules::class.java.getResourceAsStream(RESOURCE)
                ?: error("Missing bundled LTS rules: $RESOURCE")
            return stream.bufferedReader(Charsets.UTF_8).use { parse(it) }
        }

        /** Parses the Flite `TOTAL`/`INDEX`/`STATE`/`PHONE` text format. Exposed for tests. */
        internal fun parse(reader: BufferedReader): LtsRules {
            val letterStart = IntArray(ALPHABET_SIZE) { -1 }
            val states = ArrayList<State>(DEFAULT_STATE_COUNT)
            var declaredTotal = -1

            for (raw in reader.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("***")) continue
                val tokens = line.split(WHITESPACE)
                when (tokens[0]) {
                    "TOTAL" -> {
                        require(tokens.size == 2) { "Malformed LTS TOTAL line: $line" }
                        val total = tokens[1].toInt()
                        require(total > 0) { "LTS TOTAL must be positive: $line" }
                        require(declaredTotal == -1 || declaredTotal == total) {
                            "Conflicting LTS TOTAL values"
                        }
                        declaredTotal = total
                    }

                    "INDEX" -> {
                        require(tokens.size == 3) { "Malformed LTS INDEX line: $line" }
                        val index = tokens[1].toInt()
                        val letter = tokens[2]
                        require(letter.length == 1 && letter[0] in 'a'..'z') {
                            "Invalid LTS letter index: $line"
                        }
                        require(index == states.size) {
                            "LTS INDEX $index is out of order at position ${states.size}"
                        }
                        letterStart[letter[0] - 'a'] = index
                    }

                    "STATE" -> {
                        require(tokens.size == 5) { "Malformed LTS STATE line: $line" }
                        states.add(
                            State.Decision(
                                windowIndex = tokens[1].toInt(),
                                character = tokens[2].single(),
                                ifTrue = tokens[3].toInt(),
                                ifFalse = tokens[4].toInt(),
                            ),
                        )
                    }

                    "PHONE" -> {
                        require(tokens.size == 2) { "Malformed LTS PHONE line: $line" }
                        val phones = if (tokens[1] == "epsilon") {
                            emptyList()
                        } else {
                            tokens[1].split('-')
                        }
                        states.add(State.Final(phones))
                    }

                    else -> error("Unknown LTS line: $line")
                }
            }

            require(declaredTotal >= 0) { "LTS table has no TOTAL line" }
            require(declaredTotal == states.size) {
                "LTS table declares $declaredTotal states but contains ${states.size}"
            }
            require(letterStart.any { it >= 0 }) { "LTS table has no letter indexes" }

            val result = states.toTypedArray()
            for (state in result) {
                if (state is State.Decision) {
                    require(state.windowIndex in 0 until WINDOW_SIZE * 2) {
                        "LTS window index ${state.windowIndex} is out of range"
                    }
                    require(state.ifTrue in result.indices && state.ifFalse in result.indices) {
                        "LTS decision points outside the state table"
                    }
                }
            }
            return LtsRules(letterStart, result)
        }

        private val WHITESPACE = Regex("\\s+")
        private const val ALPHABET_SIZE = 26
        private const val DEFAULT_STATE_COUNT = 13_100
    }
}
