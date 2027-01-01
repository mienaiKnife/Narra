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

/**
 * Converts English X-SAMPA to the IPA phones used by the shared Sherpa-ONNX 2.x lexicon.
 *
 * Only the X-SAMPA symbols used for English are accepted. Phones are written as a compact string
 * (spaces and syllable dots are ignored), with `"` primary and `%` secondary stress before the
 * vowel they stress, `:` after a vowel for length, and `` ` `` after a vowel for rhoticity. The
 * output uses the same space-separated IPA phone convention as [ArpabetToIpa].
 *
 * Diphthongs are sequences of vowel symbols (`eI` → `e ɪ`), so they need no dedicated entries.
 * Affricates (`tS`, `dZ`) are sequences too, matching `ArpabetToIpa`'s `t ʃ` and `d ʒ`.
 * Rhotic vowels follow the lexicon's inventory: `@`` → `ɚ` and `3`` → `ɜː`.
 */
object XsampaToIpa {
    /** Bumped when [VOWELS] or [CONSONANTS] changes; the lexicon patch revision includes it. */
    const val VERSION: Int = 1

    /** Conservative cap so a pasted wall of text cannot bloat the lexicon or the UI. */
    const val MAX_TOKENS: Int = 128

    private data class Vowel(
        val ipa: String,
        val rhotic: String? = null,
    )

    private val VOWELS: Map<Char, Vowel> =
        mapOf(
            'i' to Vowel("i"),
            'I' to Vowel("ɪ"),
            'e' to Vowel("e"),
            'E' to Vowel("ɛ"),
            '{' to Vowel("æ"),
            'V' to Vowel("ʌ"),
            '@' to Vowel("ə", rhotic = "ɚ"),
            '3' to Vowel("ɜ", rhotic = "ɜː"),
            'A' to Vowel("ɑ"),
            'Q' to Vowel("ɒ"),
            'O' to Vowel("ɔ"),
            'U' to Vowel("ʊ"),
            'u' to Vowel("u"),
            'o' to Vowel("o"),
            'a' to Vowel("a"),
        )

    private val CONSONANTS: Map<Char, String> =
        mapOf(
            'p' to "p",
            'b' to "b",
            't' to "t",
            'd' to "d",
            'k' to "k",
            'g' to "ɡ",
            'f' to "f",
            'v' to "v",
            'T' to "θ",
            'D' to "ð",
            's' to "s",
            'z' to "z",
            'S' to "ʃ",
            'Z' to "ʒ",
            'h' to "h",
            'm' to "m",
            'n' to "n",
            'N' to "ŋ",
            'l' to "l",
            'r' to "ɹ",
            'w' to "w",
            'j' to "j",
        )

    /** Vowel symbols accepted in the pronunciation field, without stress or modifiers. */
    val vowelSymbols: Set<Char> get() = VOWELS.keys

    /** Consonant symbols accepted in the pronunciation field. */
    val consonantSymbols: Set<Char> get() = CONSONANTS.keys

    sealed interface Result {
        data class Success(val ipa: String, val phones: List<String>) : Result

        data class Failure(val reason: Error, val token: String? = null) : Result
    }

    enum class Error {
        EMPTY,
        TOO_MANY_SYMBOLS,
        UNKNOWN_SYMBOL,
        STRESS_WITHOUT_VOWEL,
    }

    /**
     * Converts [input] to space-separated IPA phones. Whitespace and syllable dots (`.`) are
     * ignored, so both `"nA:r\@` and `" n A: r\ @` are accepted.
     */
    fun convert(input: String): Result {
        val phones = ArrayList<String>(input.length)
        var pendingStress: String? = null
        var pendingStressToken: String? = null
        var index = 0

        while (index < input.length) {
            val char = input[index]
            if (char.isWhitespace() || char == '.') {
                index++
                continue
            }

            if (char == '"' || char == '%') {
                if (pendingStress != null) {
                    return Result.Failure(Error.STRESS_WITHOUT_VOWEL, pendingStressToken)
                }
                val stress = if (char == '"') "ˈ" else "ˌ"
                pendingStress = stress
                pendingStressToken = char.toString()
                index++
                continue
            }

            val vowel = VOWELS[char]
            if (vowel != null) {
                var ipa = vowel.ipa
                var length = false
                var rhotic = false
                var next = index + 1
                while (next < input.length) {
                    when (input[next]) {
                        ':' -> {
                            length = true
                            next++
                        }

                        '`' -> {
                            rhotic = true
                            next++
                        }

                        else -> break
                    }
                }
                if (rhotic) {
                    ipa = vowel.rhotic ?: "$ipa ɹ"
                }
                if (length && !ipa.endsWith("ː")) {
                    ipa = "${ipa}ː"
                }
                val phoneme = if (pendingStress != null) "$pendingStress $ipa" else ipa
                if (phones.size >= MAX_TOKENS) {
                    return Result.Failure(Error.TOO_MANY_SYMBOLS)
                }
                phones += phoneme
                pendingStress = null
                pendingStressToken = null
                index = next
                continue
            }

            // `r\` is the standard X-SAMPA symbol for ɹ; plain `r` is accepted as an English
            // convenience alias so users do not need a backslash.
            if (char == 'r' && index + 1 < input.length && input[index + 1] == '\\') {
                if (phones.size >= MAX_TOKENS) {
                    return Result.Failure(Error.TOO_MANY_SYMBOLS)
                }
                phones += "ɹ"
                index += 2
                continue
            }

            val consonant = CONSONANTS[char]
            if (consonant != null) {
                if (phones.size >= MAX_TOKENS) {
                    return Result.Failure(Error.TOO_MANY_SYMBOLS)
                }
                phones += consonant
                index++
                continue
            }

            return Result.Failure(Error.UNKNOWN_SYMBOL, char.toString())
        }

        if (pendingStress != null) {
            return Result.Failure(Error.STRESS_WITHOUT_VOWEL, pendingStressToken)
        }
        if (phones.isEmpty()) return Result.Failure(Error.EMPTY)
        return Result.Success(ipa = phones.joinToString(" "), phones = phones)
    }
}
