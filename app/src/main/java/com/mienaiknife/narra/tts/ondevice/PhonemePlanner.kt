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

import java.util.Locale

/**
 * Builds pre-phonemized input for a sentence the lexicon frontend cannot fully pronounce.
 *
 * The planner returns `null` when every word can be resolved from the downloaded lexicon, so the
 * engine keeps the native text path and its current prosody. It returns Unicode code points when at
 * least one word needs pre-phonemized input: a letter-to-sound fallback, a generated possessive or
 * plural suffix, or letter-by-letter spelling. Known words, phrases, compounds and acronyms still
 * use the lexicon's phones; the G2P engine is the last resort before letter-by-letter spelling.
 *
 * Phones are filtered against the selected model's `tokens.txt`; if a phone is unknown the whole
 * sentence falls back to the text path rather than synthesizing a distorted word.
 *
 * The output uses the same codepoint layout as the native lexicon frontend: the phones of one word
 * are concatenated with no separator, and words are separated by exactly one space. That matters
 * because Piper's `tokens.txt` includes a space symbol, so an "extra" space is not ignored — it
 * becomes a word-boundary token and, between every phone, makes the whole sentence sound wrong.
 */
internal class PhonemePlanner(
    private val index: LexiconIndex,
    private val pronunciations: LexiconPronunciations,
    private val g2p: GraphemeToPhoneme,
    private val inventory: ModelPhoneInventory,
) {
    /**
     * Code points for [sentence], or `null` when the sentence does not need the phoneme path.
     */
    fun plan(sentence: String): IntArray? {
        val words = WORD.findAll(sentence).toList()
        if (words.isEmpty()) return null

        val output = StringBuilder(sentence.length * 2)
        var cursor = 0
        var position = 0
        var needsPhonemePath = false

        while (position < words.size) {
            val match = words[position]
            appendPunctuation(output, sentence, cursor, match.range.first)

            val phrase = longestPhrase(words, position, sentence)
            if (phrase != null) {
                val filtered = inventory.sanitize(phrase.phones) ?: return null
                appendPhones(output, listOf(filtered))
                cursor = phrase.end
                position += phrase.words.size
                continue
            }

            val resolved = resolve(match.value) ?: return null
            needsPhonemePath = needsPhonemePath || resolved.needsPhonemePath
            val filtered = resolved.words.map { inventory.sanitize(it) ?: return null }
            appendPhones(output, filtered)
            cursor = match.range.last + 1
            position++
        }

        appendPunctuation(output, sentence, cursor, sentence.length)
        if (!needsPhonemePath) return null

        val text = output.toString().trimEnd()
        if (text.isEmpty()) return null
        return inventory.toCodepoints(text)
    }

    /** The longest phrase entry starting at [start] whose words are only separated by whitespace. */
    private fun longestPhrase(
        words: List<MatchResult>,
        start: Int,
        sentence: String,
    ): Phrase? {
        val longest = minOf(pronunciations.maxPhraseWords, words.size - start)
        for (length in longest downTo 2) {
            var gapsAreWhitespace = true
            for (index in start until start + length - 1) {
                val gap = sentence.substring(words[index].range.last + 1, words[index + 1].range.first)
                if (gap.any { !it.isWhitespace() }) {
                    gapsAreWhitespace = false
                    break
                }
            }
            if (!gapsAreWhitespace) continue

            val phraseWords = (start until start + length).map { words[it].value }
            val phones = pronunciations.phrasePhones(phraseWords) ?: continue
            return Phrase(phraseWords, words[start + length - 1].range.last + 1, phones)
        }
        return null
    }

    private fun resolve(token: String): Resolved? {
        if ('-' in token) return resolveHyphenated(token)
        resolvePossessive(token)?.let { return it }
        // Spell an initialism before the dictionary lookup: the lookup is case-insensitive, so `US`
        // would resolve to the pronoun "us" and `UN` to "un".
        if (SpeechTextPreparer.isForcedInitialism(token)) return resolveAcronym(token)
        // A dictionary entry wins over acronym spelling. `IDS` is stored as the lowercase `ids`
        // (letters plus /z/), which would otherwise be read as "I D S" with "ess" for the plural.
        exactWord(token)?.let { return it }
        // Spell an all-caps token as letters before treating a trailing "S" as a plural: `AWS`,
        // `DNS` and `GPS` are genuine acronyms, and the text path makes the same choice.
        if (isUppercaseAcronym(token)) return resolveAcronym(token)
        // Mixed-case plurals come next so `GPUs` ends in /z/, not the letter "ess".
        resolvePlural(token)?.let { return it }
        return resolveSimple(token)
    }

    /** Phones of a single-word dictionary entry, without any fallback. */
    private fun exactWord(token: String): Resolved? = pronunciations.singleWordPhones(token)?.let { Resolved(listOf(it), needsPhonemePath = false) }

    /**
     * Resolves each hyphen-separated part, so a known part is not lost when another part is OOV.
     *
     * A hyphen is not a word boundary natively, so parts whose dictionary entries are all known are
     * emitted as one spoken word. When a part needs G2P, [SpeechTextPreparer] spaces the parts out
     * before synthesis, and the planner matches that by giving each part its own word boundary.
     */
    private fun resolveHyphenated(token: String): Resolved? {
        val parts = token.split('-').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        val resolvedParts = parts.map { resolve(it) ?: return null }
        // A forced initialism must keep a word boundary instead of being glued into the hyphenated
        // word, so the spelled letters are not run together with the next part.
        val forcedInitialism = parts.any { SpeechTextPreparer.isForcedInitialism(it) }
        val needsPhonemePath = forcedInitialism || resolvedParts.any { it.needsPhonemePath }
        // A camelCase part is already several words (`OpenCode-based`), so those boundaries must not
        // be glued back together even when every phone came from the dictionary.
        val hasWordBoundaries = resolvedParts.any { it.words.size > 1 }
        if (needsPhonemePath || hasWordBoundaries) {
            return Resolved(resolvedParts.flatMap { it.words }, needsPhonemePath)
        }

        val phones = StringBuilder()
        for (resolved in resolvedParts) {
            for (word in resolved.words) {
                if (phones.isNotEmpty()) phones.append(' ')
                phones.append(word)
            }
        }
        return Resolved(listOf(phones.toString()), needsPhonemePath = false)
    }

    /**
     * Possessives speak the stem and append the real /s/, /z/ or /ɪz/ suffix computed from the
     * stem's last phone. A known contraction such as `it's` keeps its dictionary entry, and a known
     * plural possessive (`controllers'`) speaks the plural unchanged.
     */
    private fun resolvePossessive(token: String): Resolved? {
        val key = token.lowercase(Locale.ROOT)
        if (key.endsWith("'s") && key.length > 2) {
            exactWord(token)?.let { return it }
            val stem = resolveSimple(token.dropLast(2)) ?: return null
            return appendSuffix(stem, sibilantSuffix(stem))
        }

        if (key.endsWith("'") && key.length > 1) {
            // Plural possessive: the plural word itself is what is spoken.
            return resolve(token.dropLast(1))
        }
        return null
    }

    /**
     * A plural whose singular is known: speak the singular's phones and append the correct suffix.
     * The native text path would otherwise drop the plural, split it (`APIs` -> "ap is"), or read a
     * separate "s" as "ess" (`GPUs` -> "G P U S").
     */
    private fun resolvePlural(token: String): Resolved? {
        // Possessives and hyphenated words are handled before this point.
        if (token.any { !it.isLetter() }) return null
        val key = token.lowercase(Locale.ROOT)
        if (!key.endsWith("s") || key.length < 3) return null
        val stem = SpeechTextPreparer.pluralStem(token, index)
            ?: SpeechTextPreparer.uppercaseAcronymStem(token)
            ?: return null
        val resolvedStem = resolveSimple(stem) ?: return null
        return appendSuffix(resolvedStem, sibilantSuffix(resolvedStem))
    }

    /** Acronyms are intentionally spelled letter by letter; that is not an OOV fallback. */
    private fun resolveAcronym(token: String): Resolved? {
        val letters = token.filter { it.isLetter() }.lowercase(Locale.ROOT)
        if (letters.isEmpty()) return null

        val words = ArrayList<String>(letters.length)
        for (letter in letters) {
            words.add(pronunciations.singleWordPhones(letter.toString()) ?: return null)
        }
        return Resolved(words, needsPhonemePath = false)
    }

    /**
     * A PascalCase or camelCase compound is spoken as the words it was built from. Unlike a
     * hyphenated compound there is no native boundary to preserve, so every part keeps its own
     * word boundary. Each part goes through the full resolver, so an unknown part can still use G2P
     * and a known acronym part keeps its letters.
     */
    private fun resolveCamelCase(token: String): Resolved? {
        val parts = SpeechTextPreparer.camelCaseParts(token) ?: return null
        val resolvedParts = parts.map { resolve(it) ?: return null }
        return Resolved(
            resolvedParts.flatMap { it.words },
            needsPhonemePath = resolvedParts.any { it.needsPhonemePath },
        )
    }

    private fun resolveSimple(token: String): Resolved? {
        val known = SpeechTextPreparer.knownSpokenForm(token, index)
        if (known != null) {
            resolveKnownForm(known)?.let { return it }
        }

        // `knownSpokenForm` only returns a camelCase split when every part is a dictionary word.
        // Otherwise resolve the parts here so an unknown one can still reach G2P or spelling.
        if (!index.knows(token)) {
            resolveCamelCase(token)?.let { return it }
        }

        // The tokenizer strips sentence punctuation, so an abbreviation such as `Mr.` reaches us
        // as `Mr` while the lexicon stores `mr.`. Try the dotted key before falling back to G2P.
        pronunciations.singleWordPhones("$token.")?.let {
            return Resolved(listOf(it), needsPhonemePath = false)
        }

        // Fold accents before G2P. The letter-to-sound rules only cover a-z, and an accented OOV
        // name such as `d'Opéra` would otherwise reject the whole sentence plan. That is expensive
        // for the rest of the sentence: every other OOV word falls back to text spelling, so an
        // unrelated name like `Zarya` ends up read as "z a r y a".
        val folded = SpeechTextPreparer.asciiFold(token) ?: return null
        val clean = folded.filter { it.isLetter() }.lowercase(Locale.ROOT)
        if (clean.isEmpty() || clean.any { it !in 'a'..'z' }) return null

        val phones = g2p.phonemize(clean)
        if (phones != null) return Resolved(listOf(phones), needsPhonemePath = true)

        return spellLetters(token)
    }

    /**
     * Looks up the phones of a form produced by [SpeechTextPreparer.knownSpokenForm]. A form can be
     * several words (`multi modal`, `l l m`), and every piece must have a single-word entry.
     */
    private fun resolveKnownForm(form: String): Resolved? {
        val pieces = form.split(WHITESPACE).filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return null

        val words = ArrayList<String>(pieces.size)
        for (piece in pieces) {
            words.add(pronunciations.singleWordPhones(piece) ?: return null)
        }
        return Resolved(words, needsPhonemePath = false)
    }

    /** Last-resort spelling, only used when the G2P engine cannot produce a pronunciation. */
    private fun spellLetters(token: String): Resolved? {
        val letters = token.filter { it.isLetter() }.lowercase(Locale.ROOT)
        if (letters.isEmpty()) return null

        val words = ArrayList<String>(letters.length)
        for (letter in letters) {
            words.add(pronunciations.singleWordPhones(letter.toString()) ?: return null)
        }
        return Resolved(words, needsPhonemePath = true)
    }

    /**
     * Attaches [suffix] to the final spoken word. Keeping it on the last word (rather than as a new
     * word) preserves letter boundaries for a spelled acronym: `GPU` + /z/ is "G P Uz", not
     * "G P U z".
     */
    private fun appendSuffix(resolved: Resolved, suffix: String): Resolved {
        if (resolved.words.isEmpty()) return Resolved(listOf(suffix), needsPhonemePath = true)
        val words = resolved.words.toMutableList()
        words[words.lastIndex] = words.last() + " " + suffix
        return Resolved(words, needsPhonemePath = true)
    }

    /**
     * The regular plural/possessive suffix from the stem's final phone: /ɪz/ after a sibilant, /s/
     * after a voiceless consonant, and /z/ otherwise.
     */
    private fun sibilantSuffix(resolved: Resolved): String {
        val lastPhone = resolved.words.lastOrNull()
            ?.split(WHITESPACE)
            ?.lastOrNull { it.isNotEmpty() && it !in STRESS_MARKS }
            ?: return "z"
        return when (lastPhone) {
            "s", "z", "ʃ", "ʒ" -> "ɪ z"
            "p", "t", "k", "f", "θ" -> "s"
            else -> "z"
        }
    }

    /**
     * Appends [words] to [output], concatenating the phones inside a word and separating words by
     * one space. The native lexicon frontend emits a word's phones as one contiguous codepoint run
     * and only the space between words is a model token, so a separator between phones would be
     * spoken as an extra word boundary.
     */
    private fun appendPhones(output: StringBuilder, words: List<String>) {
        for (word in words) {
            val phones = word.filterNot { it.isWhitespace() }
            if (phones.isEmpty()) continue
            if (output.isNotEmpty() && output.last() != ' ') output.append(' ')
            output.append(phones)
        }
    }

    private fun appendPunctuation(
        output: StringBuilder,
        text: String,
        from: Int,
        to: Int,
    ) {
        for (index in from until to) {
            if (text[index] !in PUNCTUATION) continue
            while (output.isNotEmpty() && output.last() == ' ') {
                output.deleteCharAt(output.length - 1)
            }
            output.append(text[index])
        }
    }

    private fun isUppercaseAcronym(token: String): Boolean = token.length in 2..6 && token.all { it in 'A'..'Z' }

    private data class Resolved(
        /** Spoken words; each word is a space-separated phone string. */
        val words: List<String>,
        /** Whether this word needs `phoneme_codepoints` rather than the native text path. */
        val needsPhonemePath: Boolean,
    )

    private data class Phrase(
        val words: List<String>,
        val end: Int,
        val phones: String,
    )

    companion object {
        /**
         * A word as the native frontend sees it before lookup: letters with internal apostrophes
         * and hyphens. This mirrors [SpeechTextPreparer]'s tokenizer.
         */
        private val WORD = Regex("[\\p{L}]+(?:['’\\-][\\p{L}]+)*['’]?")

        private val WHITESPACE = Regex("\\s+")
        private val STRESS_MARKS = setOf("ˈ", "ˌ", "ː")
        private val PUNCTUATION = setOf('.', ',', '!', '?', ';', ':')
    }
}
