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

import java.text.Normalizer
import java.util.Locale

/**
 * Makes text pronounceable by the Sherpa-ONNX 2.x lexicon frontend.
 *
 * [SpeechTextNormalizer] handles everything that can be rewritten without knowing the dictionary
 * (digits, currency, punctuation). This pass knows the words the lexicon actually contains — see
 * [LexiconIndex] — and rewrites the ones the native engine would silently drop:
 *
 * - Known words, contractions, and components of multi-word entries are left alone.
 * - Hyphenated words stay hyphenated when every piece is known; otherwise the pieces are spoken
 *   separately instead of letting the native hyphen-join produce a word it cannot look up.
 * - Possessives keep the known singular stem (`company's` -> `company`) and never emit the separate
 *   "s" the native tokenizer would read as "ess". The phoneme path adds the possessive /s/, /z/ or
 *   /ɪz/ sound when it is available.
 * - Plurals use a known singular stem (`APIs` -> `api`) before any compound split, so `APIs` is not
 *   read as "ap is"; an all-caps acronym keeps its letters (`GPUs` -> `g p u`).
 * - Short all-caps acronyms are spelled (`LLM` -> `L L M`). A few initialisms are spelled even
 *   when the lexicon has a lowercase word with the same spelling (`US` -> `U S`, not "us").
 * - PascalCase and camelCase compounds split at their case boundaries (`OpenCode` -> `Open Code`,
 *   `mienaiKnife` -> `mienai knife`), so each part can be looked up or fall back on its own.
 *
 * - Other unknown words are decomposed into known pieces (`multimodal` -> `multi modal`,
 *   `wokeness` -> `woke ness`) or inflected stems, and spelled as a last resort. A name is never
 *   left silent.
 *
 * Every rewrite keeps the source mapping, so highlighting still expands to the original word.
 * The rules are English-specific: only English lexicons are supported today (see `ModelLexicons`),
 * and another language would need its own strategy rather than spelling its words letter by letter.
 */
internal object SpeechTextPreparer {
    /** Words beyond this length are left alone: spelling them would be noise. */
    private const val MAX_WORD_LENGTH = 40

    /**
     * A word as the native frontend sees it before lookup: letters with internal apostrophes and
     * hyphens. Digits were already expanded by [SpeechTextNormalizer].
     */
    private val WORD = Regex("[\\p{L}]+(?:['’\\-][\\p{L}]+)*['’]?")

    /** Suffixes whose removal can leave a known stem, longest first. */
    private val INFLECTION_SUFFIXES = listOf("ing", "est", "ies", "ied", "ed", "es", "er", "ly", "s")
    private val E_RESTORING_SUFFIXES = setOf("ing", "ed", "es", "er", "est")
    private val DOUBLING_SUFFIXES = setOf("ing", "ed", "er", "est")

    /**
     * Derivation suffixes that are not standalone lexicon words. When only the stem is known, the
     * stem is spoken and the suffix is dropped rather than turned into a bogus word.
     */
    private val DERIVATIONAL_SUFFIXES = listOf(
        "ations", "ation", "ments", "ment", "nesses", "ness", "ities", "ity",
        "ables", "able", "ibles", "ible", "ships", "ship", "isms", "ism", "ists",
        "ist", "less", "ful", "ous", "ive", "ance", "ence", "hood", "wards",
        "ward", "wise", "dom", "ary", "ory", "ery", "ish", "age", "ize", "ise",
        "ify", "al", "ic",
    )

    /**
     * Runs [SpeechTextNormalizer] and then the lexicon-aware pass. Without an [index] — no model,
     * a non-lexicon frontend, or an index that failed to build — the normalized text is returned
     * unchanged, so callers never need a special case.
     */
    fun prepare(input: String, index: LexiconIndex?): NormalizedSpeech = prepareNormalized(SpeechTextNormalizer.normalize(input), index)

    /**
     * Applies the lexicon-aware pass to text that [SpeechTextNormalizer] already produced. The
     * synthesis loop splits a normalized paragraph into sentences, so re-normalizing each sentence
     * would be redundant and could shift the source mapping.
     */
    internal fun prepareNormalized(speech: NormalizedSpeech, index: LexiconIndex?): NormalizedSpeech {
        if (index == null || speech.text.isEmpty()) return speech
        return rewrite(speech, index)
    }

    /**
     * Best-effort **known** spoken form of [token], or `null` when no dictionary/compound/inflection
     * rule covers it. Unlike [spokenForm], this never falls back to letter-by-letter spelling, which
     * is what the phoneme planner needs: a `null` here is its cue to run the G2P engine.
     */
    internal fun knownSpokenForm(token: String, index: LexiconIndex): String? {
        if (token.length > MAX_WORD_LENGTH) return null

        val folded = asciiFold(token) ?: return null
        val key = folded.lowercase(Locale.ROOT)

        if (folded.endsWith("'") && folded.length > 1) {
            val plural = folded.dropLast(1)
            val pluralKey = plural.lowercase(Locale.ROOT)
            if (isForcedInitialism(plural)) return spellLetters(plural)
            if (index.knows(pluralKey)) return plural
            if (pluralKey.endsWith("s") && pluralKey.length > 2) {
                return knownSpokenForm(plural.dropLast(1), index)
            }
            return knownSpokenForm(plural, index)
        }

        if (isForcedInitialism(folded)) return spellLetters(folded)

        if (index.knows(key)) return folded

        if (key.endsWith("'s") && key.length > 2) {
            // Keep the singular: a possessive must not be heard as a plural ("company's" is not
            // "companies"). The planner generates the possessive suffix from the stem's phones.
            val stem = folded.dropLast(2)
            if (isForcedInitialism(stem)) return spellLetters(stem)
            return knownSpokenForm(key.dropLast(2), index)
        }

        if ('-' in key) {
            val parts = key.split('-').filter { it.isNotEmpty() }
            val forced = folded.split('-').any { isForcedInitialism(it) }
            return if (!forced && parts.isNotEmpty() && parts.all { index.knows(it) }) key else null
        }

        if (isUppercaseAcronym(folded)) return spellLetters(folded)

        // A PascalCase or camelCase compound is made of words the writer joined; looking it up as
        // one word hides the parts. Return the known pieces only, so the planner can still run G2P
        // on a part the dictionary lacks.
        val camelParts = camelCaseParts(folded)
        if (camelParts != null) {
            val forms = ArrayList<String>(camelParts.size)
            for (part in camelParts) {
                if (isForcedInitialism(part)) {
                    forms.add(spellLetters(part))
                } else {
                    forms.add(knownSpokenForm(part, index) ?: return null)
                }
            }
            return forms.joinToString(" ")
        }

        return knownWordForm(key, index, folded)
    }

    private fun rewrite(speech: NormalizedSpeech, index: LexiconIndex): NormalizedSpeech {
        val text = speech.text
        val out = StringBuilder(text.length + 32)
        val sources = IntArrayBuilder(text.length + 32)
        var cursor = 0

        fun copyRange(from: Int, to: Int) {
            for (position in from until to) {
                out.append(text[position])
                sources.add(speech.sourceIndexAt(position))
            }
        }

        for (match in WORD.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            copyRange(cursor, start)
            val replacement = spokenForm(match.value, index)
            if (replacement == null) {
                copyRange(start, end)
            } else {
                appendMapped(out, sources, replacement, speech, start, end)
            }
            cursor = end
        }
        copyRange(cursor, text.length)

        return NormalizedSpeech(out.toString(), sources.toIntArray())
    }

    /**
     * Spoken replacement for [token], or `null` when the token can be copied unchanged. A rewritten
     * token's characters all map to the token's original source range, so a highlight that lands on
     * any spelled letter still expands to the displayed word.
     */
    private fun spokenForm(token: String, index: LexiconIndex): String? {
        if (token.length > MAX_WORD_LENGTH) return null

        // A word that cannot be folded to ASCII (CJK, ß, ...) is left alone rather than mangled.
        val folded = asciiFold(token) ?: return null
        val key = folded.lowercase(Locale.ROOT)

        // Known entries, contractions (it's, let's), and phrase components read correctly natively.
        // A trailing apostrophe is handled first: the native lookup already ignores it, so a known
        // plural possessive like "controllers'" would otherwise slip through with the mark intact.
        if (folded.endsWith("'") && folded.length > 1) {
            val plural = folded.dropLast(1)
            val pluralKey = plural.lowercase(Locale.ROOT)
            if (isForcedInitialism(plural)) return spellLetters(plural)
            if (index.knows(pluralKey)) return plural
            // Plural possessive of an unknown word: drop the plural "s" too rather than spell it.
            if (pluralKey.endsWith("s") && pluralKey.length > 2) {
                val stem = plural.dropLast(1)
                return spokenForm(stem, index) ?: stem
            }
            return spokenWord(pluralKey, index, plural)
        }

        if (isForcedInitialism(folded)) return spellLetters(folded)

        if (index.knows(key)) return folded.takeIf { it != token }

        if (key.endsWith("'s") && key.length > 2) {
            val stem = key.dropLast(2)
            // Keep the singular and never emit the leftover "s": the native tokenizer would read it
            // as "ess", and a known plural would change the word's number ("company's" is not
            // "companies"). The phoneme path appends the possessive suffix instead.
            val originalStem = folded.dropLast(2)
            if (isForcedInitialism(originalStem)) return spellLetters(originalStem)
            return spokenForm(stem, index) ?: stem
        }

        if ('-' in key) {
            val parts = folded.split('-').filter { it.isNotEmpty() }
            val forced = parts.any { isForcedInitialism(it) }
            if (!forced && parts.isNotEmpty() && parts.all { index.knows(it.lowercase(Locale.ROOT)) }) {
                return null
            }
            // Spacing the pieces out keeps the native hyphen-join from gluing a spelled word.
            return parts.joinToString(" ") { part ->
                if (isForcedInitialism(part)) {
                    spellLetters(part)
                } else {
                    spokenWord(part.lowercase(Locale.ROOT), index, part)
                }
            }
        }

        if (isUppercaseAcronym(folded)) return spellLetters(folded)

        // Tools and handles often spell a compound in PascalCase or camelCase (`OpenCode`,
        // `mienaiKnife`). The native lookup only knows the joined string, so the part boundaries
        // are the best evidence of where the words are. Each part still goes through the normal
        // decomposition, so a known part keeps its dictionary reading.
        camelCaseParts(folded)?.let { parts ->
            return parts.joinToString(" ") { part ->
                if (isForcedInitialism(part)) {
                    spellLetters(part)
                } else {
                    spokenWord(part.lowercase(Locale.ROOT), index, part)
                }
            }
        }

        return spokenWord(key, index, folded).takeIf { it != key }
    }

    /**
     * Best-effort spoken form of a single word; always returns something pronounceable.
     *
     * Order matters: a known decomposition, inflection or derivation is preferred over the
     * letter-by-letter fallback, so a long word with a known root (`downloadable`) is not spelled
     * out one letter at a time. Spelling is only reached when nothing else matches.
     */
    private fun spokenWord(word: String, index: LexiconIndex, original: String): String = knownWordForm(word, index, original) ?: spellLetters(word)

    /**
     * The dictionary/compound/inflection form of [word], or `null` when only spelling is left.
     * Shared by [spokenWord] and [knownSpokenForm] so the text path and the phoneme path make the
     * same decomposition decisions. [original] keeps the source casing because an all-caps acronym
     * must be recognized before [word] was lowercased for lookup.
     */
    private fun knownWordForm(word: String, index: LexiconIndex, original: String): String? {
        if (index.knows(word)) return word
        // A plural with a known singular must not reach `decompose`: that turns "APIs" into
        // "ap is" and "URLs" into "ur ls". Try the stem first, then a compound split.
        pluralStem(word, index)?.let { return it }
        decompose(word, index)?.let { return it }
        inflectedStem(word, index)?.let { return it }
        derivationalStem(word, index)?.let { return it }
        // An acronym plural whose stem is not a lexicon word keeps its letters and drops the "s":
        // the native tokenizer would read a trailing "s" as "ess" ("GPUs" -> "g p u s").
        uppercaseAcronymStem(original)?.let { return spellLetters(it) }
        return null
    }

    /**
     * Known singular behind a regular plural (`APIs` -> `API`, `roses` -> `rose`, `cities` ->
     * `city`), or `null` when no dictionary entry covers it.
     *
     * The "es" case prefers the restored `-e` stem first (`uses` -> `use`, `roses` -> `rose`)
     * because the bare stem can be a different word (`us`, `ros`), then the sibilant stem
     * (`buses` -> `bus`, `watches` -> `watch`). A word ending in `ss` is not a plural.
     */
    internal fun pluralStem(word: String, index: LexiconIndex): String? {
        val key = word.lowercase(Locale.ROOT)
        if (key.length < 3 || key.endsWith("ss")) return null

        if (key.endsWith("ies") && key.length > 4) {
            val singular = word.dropLast(3) + "y"
            if (index.knows(singular)) return singular
        }

        if (key.endsWith("es") && key.length > 3) {
            val stem = word.dropLast(2)
            if (stem.isNotEmpty()) {
                val restored = stem + "e"
                if (index.knows(restored)) return restored
                if (takesEsPlural(stem) && index.knows(stem)) return stem
            }
        }

        if (key.endsWith("s") && key.length > 2) {
            val stem = word.dropLast(1)
            if (index.knows(stem)) return stem
        }
        return null
    }

    /**
     * Whether [stem] takes the `-es` plural (`bus`, `box`, `watch`, `potato`). Without this check a
     * word such as `Kubernetes` loses its `-es` and is read as "ku bernet".
     */
    private fun takesEsPlural(stem: String): Boolean {
        val key = stem.lowercase(Locale.ROOT)
        return key.endsWith("s") ||
            key.endsWith("x") ||
            key.endsWith("z") ||
            key.endsWith("ch") ||
            key.endsWith("sh") ||
            key.endsWith("o")
    }

    /**
     * Splits an unknown word into two known pieces, e.g. `multimodal` -> `multi modal`. Splits are
     * tried with the shortest known prefix first so `wokeness` becomes `woke ness` rather than
     * `woken ess`. Pronunciation is what matters here, so a semantically odd split is acceptable.
     */
    private fun decompose(word: String, index: LexiconIndex): String? {
        if (word.length < 4) return null
        for (split in 2 until word.length - 1) {
            val left = word.substring(0, split)
            if (!index.knows(left)) continue
            val right = word.substring(split)
            if (index.knows(right)) return "$left $right"
            inflectedStem(right, index)?.let { return "$left $it" }
        }
        return null
    }

    /**
     * Known stem behind a regular inflection: `organising` -> `organise`, `cities` -> `city`,
     * `running` -> `run`. Only the stem is spoken; the inflection is not turned into a word.
     *
     * A restored stem is checked before the bare one because the bare form is often a different
     * word: `hoped` is `hope`, not `hop`, and `studies` is `study`, not `stud`.
     */
    private fun inflectedStem(word: String, index: LexiconIndex): String? {
        if (word.length < 4) return null
        for (suffix in INFLECTION_SUFFIXES) {
            if (!word.endsWith(suffix)) continue
            val stem = word.dropLast(suffix.length)
            if (stem.length < 2) continue
            if (suffix == "ies" || suffix == "ied") {
                val singular = stem + "y"
                if (index.knows(singular)) return singular
            }
            if (suffix in E_RESTORING_SUFFIXES) {
                val restored = stem + "e"
                if (index.knows(restored)) return restored
            }
            // A bare "-es" stem is only valid after a sibilant or "-o"; otherwise the "e" belongs
            // to the stem and the restored form above is the only correct reading.
            if (suffix == "es" && !takesEsPlural(stem)) continue
            if (index.knows(stem)) return stem
            if (suffix in DOUBLING_SUFFIXES && stem.length > 2 && stem.last() == stem[stem.length - 2]) {
                val undoubled = stem.dropLast(1)
                if (index.knows(undoubled)) return undoubled
            }
        }
        return null
    }

    /** Known stem behind a non-word suffix: `wokeness` -> `woke`. */
    private fun derivationalStem(word: String, index: LexiconIndex): String? {
        for (suffix in DERIVATIONAL_SUFFIXES) {
            if (!word.endsWith(suffix)) continue
            val stem = word.dropLast(suffix.length)
            if (stem.length < 4) continue
            if (index.knows(stem)) return stem
            // Consonant + "al"/"ise" often drop an "e": "organisational" -> "organise".
            if (index.knows(stem + "e")) return stem + "e"
        }
        return null
    }

    private fun isUppercaseAcronym(word: String): Boolean = word.length in 2..6 && word.all { it in 'A'..'Z' }

    /**
     * All-caps initialisms that must be spelled even though the lexicon also contains a lowercase
     * word with the same spelling. The native lookup is case-insensitive, so `US` (United States)
     * would be read as the pronoun "us" and `UN` as "un". Acronyms the lexicon already stores with a
     * letter pronunciation (`ID`, `AI`, `TV`, `PC`, `UK`, `USA`) need no entry here.
     */
    private val FORCED_INITIALISMS = setOf("US", "UN")

    /** Whether [token] is an initialism that must be spelled despite a known lowercase homograph. */
    internal fun isForcedInitialism(token: String): Boolean = token in FORCED_INITIALISMS

    /** `GPUs` -> `GPU`, so the plural "s" is not read as the letter "ess". */
    internal fun uppercaseAcronymStem(word: String): String? {
        val key = word.lowercase(Locale.ROOT)
        if (!key.endsWith("s") || key.length <= 2) return null
        return word.dropLast(1).takeIf { isUppercaseAcronym(it) }
    }

    /**
     * Splits a PascalCase or camelCase compound at its case boundaries: `OpenCode` ->
     * [`Open`, `Code`], `mienaiKnife` -> [`mienai`, `Knife`], `XMLParser` -> [`XML`, `Parser`].
     * Returns `null` when [word] has no internal boundary, so a plain word or an all-caps acronym is
     * left to the normal lookup. Apostrophes and hyphens are not boundaries here: contractions are
     * handled before this and hyphenated words have their own pass.
     */
    internal fun camelCaseParts(word: String): List<String>? {
        if (word.length < 2) return null
        var start = 0
        val parts = ArrayList<String>(2)
        for (index in 1 until word.length) {
            val previous = word[index - 1]
            val current = word[index]
            val next = word.getOrNull(index + 1)
            // A lone trailing "s" after a capital run is a plural, not a new word: `APIs` must not
            // become `AP Is`; the plural rules already know how to speak `api` + /z/.
            val pluralSuffix = next == 's' && index + 2 == word.length
            val boundary = (previous.isLowerCase() && current.isUpperCase()) ||
                // The last capital of a run starts the next word: `XMLParser` -> `XML`, `Parser`.
                (previous.isUpperCase() && current.isUpperCase() && next?.isLowerCase() == true && !pluralSuffix)
            if (boundary) {
                parts.add(word.substring(start, index))
                start = index
            }
        }
        if (start == 0) return null
        parts.add(word.substring(start))
        return parts
    }

    /** `LLM` -> `L L M`. The lexicon has every single letter as a word. */
    private fun spellLetters(word: String): String {
        val letters = word.filter { it.isLetter() }
        if (letters.isEmpty()) return word
        return letters.toCharArray().joinToString(" ") { it.toString() }
    }

    /**
     * Removes accents when that yields ASCII (`café` -> `cafe`). Returns `null` for words that
     * cannot be folded, which callers leave unchanged.
     */
    internal fun asciiFold(word: String): String? {
        if (word.all { it.code < 0x80 }) return word
        val decomposed = Normalizer.normalize(word, Normalizer.Form.NFD)
        val folded = StringBuilder(decomposed.length)
        for (char in decomposed) {
            when {
                Character.getType(char) == Character.NON_SPACING_MARK.toInt() -> Unit
                char.code < 0x80 -> folded.append(char)
                else -> return null
            }
        }
        return folded.toString()
    }

    private fun appendMapped(
        out: StringBuilder,
        sources: IntArrayBuilder,
        replacement: String,
        speech: NormalizedSpeech,
        start: Int,
        end: Int,
    ) {
        val firstSource = speech.sourceIndexAt(start)
        val lastSource = speech.sourceIndexAt(end - 1)
        val rangeStart = minOf(firstSource, lastSource)
        val rangeLength = maxOf(firstSource, lastSource) - rangeStart + 1
        for ((index, char) in replacement.withIndex()) {
            out.append(char)
            val offset = if (rangeLength <= 1) 0 else (index * rangeLength) / replacement.length
            sources.add(rangeStart + offset.coerceIn(0, rangeLength - 1))
        }
    }
}

/**
 * Growable [IntArray] used for the character-to-source map both rewrite passes carry alongside the
 * synthesized text. An `ArrayList<Int>` would box one `Integer` per character, which is the
 * per-paragraph cost this avoids.
 */
internal class IntArrayBuilder(initialCapacity: Int = 16) {
    private var values = IntArray(maxOf(initialCapacity, 16))
    private var size = 0

    fun add(value: Int) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    /** Drops the last value, mirroring `ArrayList.removeAt(size - 1)`. */
    fun removeLast() {
        if (size > 0) size--
    }

    fun toIntArray(): IntArray = values.copyOf(size)
}
