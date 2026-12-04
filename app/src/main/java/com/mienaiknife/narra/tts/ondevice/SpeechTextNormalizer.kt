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

import com.mienaiknife.narra.utils.EmailText
import com.mienaiknife.narra.utils.UrlText
import java.util.Locale

/**
 * Speech-ready text plus the mapping back to the original text it was produced from.
 *
 * Sherpa-ONNX 2.x synthesizes from a pronunciation lexicon, so digits (which the lexicon does not
 * contain) have to be spelled out. [SpeechTextNormalizer] rewrites them, which changes character
 * offsets; [sourceRange] translates a range in [text] back to the paragraph the reader displays so
 * word highlighting keeps pointing at the right characters.
 */
internal class NormalizedSpeech(
    val text: String,
    private val sourceIndexByChar: IntArray,
) {
    /**
     * Maps a `[startChar, endChar)` range in [text] to the original text, or `null` when the range
     * is empty or out of bounds.
     */
    fun sourceRange(startChar: Int, endChar: Int): IntRange? {
        if (startChar < 0 || startChar >= endChar || endChar > sourceIndexByChar.size) return null
        val start = sourceIndexByChar[startChar]
        val end = sourceIndexByChar[endChar - 1]
        return start..end
    }

    /**
     * Original index for one character of [text]. Used when composing a second rewrite pass, which
     * has to carry the existing mapping forward.
     */
    internal fun sourceIndexAt(charIndex: Int): Int = sourceIndexByChar[charIndex]

    companion object {
        /** Mapping for text that was already speech-ready. */
        fun identity(text: String): NormalizedSpeech = NormalizedSpeech(text, IntArray(text.length) { it })
    }

    /**
     * Copies `range` into a standalone speech slice while keeping each character mapped to the
     * original paragraph. Used to process one sentence at a time without losing highlight offsets.
     */
    fun slice(range: IntRange): NormalizedSpeech {
        if (range.isEmpty()) return NormalizedSpeech("", IntArray(0))
        require(range.first >= 0 && range.last < text.length) {
            "Slice $range is outside text of length ${text.length}"
        }
        val sliceText = text.substring(range.first, range.last + 1)
        val sources = IntArray(sliceText.length) { sourceIndexAt(range.first + it) }
        return NormalizedSpeech(sliceText, sources)
    }
}

/**
 * Rewrites text into something Sherpa-ONNX 2.x can pronounce from its English lexicon.
 *
 * The 2.x lexicons contain no digits, so "2026" or "CVE-2026-120382" are dropped as out-of-
 * vocabulary words and the sentence loses information. This expands numbers, currency, percentages
 * and ordinals into words, reads four-digit years and their decades the way English speakers say
 * them ("1968" -> "nineteen sixty-eight", "1990s" -> "nineteen nineties"), expands a currency
 * magnitude so "$500k" and "$5 million" become "five hundred thousand dollars" and "five million
 * dollars" instead of leaving the suffix stranded, replaces "&" with "and",
 * turns numeric ranges into "to", converts typographic apostrophes to the ASCII apostrophe the
 * lexicon uses as a key for contractions, collapses runs of sentence punctuation ("...", "?!",
 * "!!!") to a single mark, and separates punctuation the native tokenizer does not strip from the
 * words it is attached to. URLs are read as words for their punctuation (`https://example.com` ->
 * "h t t p s colon slash slash example dot com") so the native tokenizer does not drop the scheme,
 * dots and slashes or split the URL into several sentences at its periods and colon. Email addresses
 * get the same treatment so an address is not half-dropped: `admin@example.com` becomes
 * "admin at example dot com". Only English
 * output is produced because the on-device engine only ships an English lexicon; models for other
 * languages fail before reaching this class.
 */
internal object SpeechTextNormalizer {
    /**
     * Apostrophe-like characters that appear in web and EPUB text but are not the ASCII apostrophe
     * the pronunciation lexicon uses as a word key.
     */
    private const val TYPOGRAPHIC_APOSTROPHES = "’‘‛ʼ′‵"

    /**
     * Punctuation the native frontend does not strip. `TokenizeFromLexiconStr` splits on whitespace
     * and removes only `,` `.` `!` `?` `;` `:`, so any other mark left attached to a word becomes
     * part of the lookup key and the whole token is dropped ("OOV word skipped: '(or'"). A space on
     * either side keeps the word intact; the lone mark is then dropped harmlessly. Runs collapse to
     * one space: `f(x)` becomes `f ( x )`, not `f  (  x  )`.
     *
     * The ASCII apostrophe is deliberately absent: the lexicon keys contractions and possessives
     * with it (`don't`, `controllers'`), and the native lookup already strips it at token edges.
     */
    private const val SEPARATED_PUNCTUATION = "()[]{}<>\"«»“”„‹›#/\\|+=~^*@©®™°_\$%`"

    /** Spoken names for the symbols a URL can contain. */
    private val URL_SYMBOLS = mapOf(
        '.' to "dot",
        '/' to "slash",
        ':' to "colon",
        '?' to "question mark",
        '#' to "hash",
        '&' to "and",
        '=' to "equals",
        '%' to "percent",
        '-' to "dash",
        '_' to "underscore",
        '+' to "plus",
        '@' to "at",
        '~' to "tilde",
        ',' to "comma",
        ';' to "semicolon",
        '!' to "exclamation mark",
        '*' to "star",
        '$' to "dollar",
        '\'' to "apostrophe",
        '(' to "open parenthesis",
        ')' to "close parenthesis",
        '[' to "open bracket",
        ']' to "close bracket",
        '{' to "open brace",
        '}' to "close brace",
        '\\' to "backslash",
        '|' to "vertical bar",
        '^' to "caret",
        '`' to "backtick",
    )

    /**
     * Magnitudes a currency amount can carry: `$500k`, `$5 thousand`, `$5 million`, `$2 billion`.
     * `k` is the abbreviated thousand; the others are whole words after optional whitespace.
     */
    private val CURRENCY_MAGNITUDES = listOf("thousand", "million", "billion", "trillion")

    /** Months whose following 1..31 is a day of the month ("April 23" -> "April twenty-third"). */
    private val MONTH_NAMES = setOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )

    /**
     * Window where a bare four-digit token is read as a year rather than as a cardinal. `$1968`,
     * `1968%`, `1968.5` and `1,968` are either consumed by another branch or fail [isYear], so
     * their cardinal reading is unchanged.
     */
    private const val YEAR_MIN = 1000
    private const val YEAR_MAX = 2099

    private val ones = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
        "eighteen", "nineteen",
    )
    private val tens = listOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
    )
    private val scales = listOf(
        1_000_000_000L to "billion",
        1_000_000L to "million",
        1_000L to "thousand",
    )
    private val ordinalIrregulars = mapOf(
        "one" to "first",
        "two" to "second",
        "three" to "third",
        "four" to "fourth",
        "five" to "fifth",
        "six" to "sixth",
        "seven" to "seventh",
        "eight" to "eighth",
        "nine" to "ninth",
        "ten" to "tenth",
        "eleven" to "eleventh",
        "twelve" to "twelfth",
        "thirteen" to "thirteenth",
        "fourteen" to "fourteenth",
        "fifteen" to "fifteenth",
        "sixteen" to "sixteenth",
        "seventeen" to "seventeenth",
        "eighteen" to "eighteenth",
        "nineteen" to "nineteenth",
        "twenty" to "twentieth",
        "thirty" to "thirtieth",
        "forty" to "fortieth",
        "fifty" to "fiftieth",
        "sixty" to "sixtieth",
        "seventy" to "seventieth",
        "eighty" to "eightieth",
        "ninety" to "ninetieth",
        "hundred" to "hundredth",
        "thousand" to "thousandth",
        "million" to "millionth",
        "billion" to "billionth",
    )

    fun normalize(input: String): NormalizedSpeech {
        if (input.isEmpty()) return NormalizedSpeech("", IntArray(0))

        val out = StringBuilder(input.length + 16)
        val sources = IntArrayBuilder(input.length + 16)

        fun appendPreserved(c: Char, source: Int) {
            out.append(c)
            sources.add(source)
        }

        fun trimTrailingSpace() {
            if (out.isNotEmpty() && out.last() == ' ') {
                out.setLength(out.length - 1)
                sources.removeLast()
            }
        }

        fun appendExpanded(replacement: String, sourceStart: Int, sourceLength: Int) {
            for ((index, c) in replacement.withIndex()) {
                out.append(c)
                val source = if (sourceLength <= 1) {
                    sourceStart
                } else {
                    sourceStart + (index * sourceLength) / replacement.length
                }
                sources.add(source.coerceIn(sourceStart, sourceStart + sourceLength - 1))
            }
        }

        val emails = EmailText.findAll(input).associateBy { it.start }
        val urls = UrlText.findAll(input).associateBy { it.start }

        var i = 0
        while (i < input.length) {
            val c = input[i]
            // Checked before the other punctuation rules: a URL contains marks that would otherwise
            // be separated from the adjacent letters or treated as sentence boundaries.
            val url = urls[i]
            // An email is an address too, but the URL rule above only sees the domain after the
            // "@"; matching the whole address first reads the local part and the "@" as words.
            val email = emails[i]
            // Checked before the letter-by-letter fallthrough: the native frontend ends a sentence
            // at every period, so a dotted abbreviation must be rewritten, not passed through.
            val abbreviation = if (c.isLetter()) matchAbbreviation(input, i) else null
            when {
                email != null -> {
                    appendExpanded(speakAddress(email.text), i, email.end - i)
                    i = email.end
                }

                url != null -> {
                    appendExpanded(speakAddress(url.text), i, url.end - i)
                    i = url.end
                }

                abbreviation != null -> {
                    appendExpanded(abbreviation.spoken, i, abbreviation.length)
                    i += abbreviation.length
                }

                // Bullets carry no sound and are not in the lexicon.
                c == '•' -> i++

                // Runs of sentence punctuation are unsafe: the native frontend ends a sentence at
                // every '.', '!', '?', ';' and ':', so "Wait...", "What?!" and "Wow!!" leave it
                // synthesizing sentences that contain nothing but punctuation, which the vocoder
                // renders as a click/noise. Collapse the run to one representative mark.
                isSentencePunctuation(c) -> {
                    val (end, punctuation) = collapseSentencePunctuation(input, i)
                    appendExpanded(punctuation.toString(), i, end - i)
                    i = end
                }

                // Em/en dashes are in the lexicon's out-of-vocabulary bucket and get dropped,
                // losing the pause. A comma reads the same way and is pronounceable.
                c == '—' || c == '–' -> {
                    trimTrailingSpace()
                    appendExpanded(", ", i, 1)
                    // Consume a following space so "a – b" does not end up with two.
                    i += if (i + 1 < input.length && input[i + 1].isWhitespace()) 2 else 1
                }

                // "AT&T" would otherwise become the single OOV token "ATandT".
                c == '&' -> {
                    if (out.isNotEmpty() && !out.last().isWhitespace()) appendPreserved(' ', i)
                    appendExpanded("and", i, 1)
                    if (i + 1 < input.length && input[i + 1].isLetterOrDigit()) appendPreserved(' ', i)
                    i++
                }

                // "1990-2000" is a range; "CVE-2026" is a prefix that should not be glued to the
                // number. A letter-hyphen-letter sequence (e.g. "twenty-six") is left alone.
                c == '-' &&
                    i + 1 < input.length &&
                    input[i + 1].isDigit() &&
                    i > 0 &&
                    input[i - 1].isDigit() -> {
                    appendExpanded(" to ", i, 1)
                    i++
                }

                c == '-' &&
                    i + 1 < input.length &&
                    input[i + 1].isDigit() &&
                    i > 0 &&
                    input[i - 1].isLetter() -> {
                    appendPreserved(' ', i)
                    i++
                }

                c == '-' && i + 1 < input.length && input[i + 1].isDigit() -> {
                    val end = numberEnd(input, i + 1)
                    val words = "minus " + speakNumber(input.substring(i + 1, end))
                    appendExpanded(words, i, end - i)
                    i = end
                }

                c == '$' && i + 1 < input.length && input[i + 1].isDigit() -> {
                    val end = numberEnd(input, i + 1)
                    val numbers = input.substring(i + 1, end)
                    val magnitude = currencyMagnitudeAt(input, end)
                    val consumedEnd: Int
                    val unit: String
                    if (magnitude != null) {
                        // "five hundred thousand dollars", "five million dollars".
                        consumedEnd = magnitude.end
                        unit = " ${magnitude.spoken} dollars"
                    } else {
                        consumedEnd = end
                        val value = numbers.replace(",", "").toDoubleOrNull()
                        unit = if (value == 1.0) " dollar" else " dollars"
                    }
                    appendExpanded(speakNumber(numbers) + unit, i, consumedEnd - i)
                    i = consumedEnd
                }

                // "#3" is the number, not "number three": drop the mark and let the digit branch
                // below spell the digits. The space keeps "C#3" from gluing "C" to "three".
                c == '#' && i + 1 < input.length && input[i + 1].isDigit() -> {
                    if (out.isNotEmpty() && !out.last().isWhitespace()) appendPreserved(' ', i)
                    i++
                }

                c in SEPARATED_PUNCTUATION -> {
                    if (out.isNotEmpty() && !out.last().isWhitespace()) appendPreserved(' ', i)
                    appendPreserved(c, i)
                    if (i + 1 < input.length && input[i + 1].isLetterOrDigit()) appendPreserved(' ', i)
                    i++
                }

                c.isDigit() -> {
                    // Keep identifiers readable: "v0.1" would otherwise become the single OOV
                    // token "vzero". A space lets the tokenizer split the letter from the number.
                    if (i > 0 && input[i - 1].isLetter()) appendPreserved(' ', i - 1)

                    val end = numberEnd(input, i)
                    val token = input.substring(i, end)
                    val ordinalSuffix = ordinalSuffixAt(input, end)
                    val isPercent = ordinalSuffix == null && end < input.length && input[end] == '%'
                    val isPlural = ordinalSuffix == null && !isPercent && isPluralAt(input, end)
                    val replacement = when {
                        ordinalSuffix != null -> speakOrdinal(token)
                        isPlural -> speakPlural(token)
                        isMonthDay(input, i, token) -> speakOrdinal(token)
                        isYear(input, i, token) -> speakYear(token.toInt())
                        else -> speakNumber(token)
                    }
                    val consumedEnd = when {
                        ordinalSuffix != null -> end + 2
                        isPercent -> end + 1
                        isPlural -> end + 1
                        else -> end
                    }
                    val suffix = if (isPercent) " percent" else ""
                    appendExpanded(replacement + suffix, i, consumedEnd - i)
                    // "H2O" must not become the single token "twoO".
                    if (consumedEnd < input.length && input[consumedEnd].isLetter()) {
                        appendPreserved(' ', consumedEnd)
                    }
                    i = consumedEnd
                }

                // The English lexicon keys contractions with U+0027 ("i'm", "i've"). Web articles
                // and EPUBs use typographic apostrophes, which miss the lookup: the native
                // tokenizer then falls back to splitting "I’m" into "I" + "m" (heard as "I em")
                // and "I’ve" into "I" + "ve" (heard as "I vee"). Normalize the apostrophe so the
                // contraction is looked up as a whole word.
                c in TYPOGRAPHIC_APOSTROPHES -> {
                    appendPreserved('\'', i)
                    i++
                }

                else -> {
                    appendPreserved(c, i)
                    i++
                }
            }
        }

        return NormalizedSpeech(out.toString(), sources.toIntArray())
    }

    /**
     * Reads a URL or email address the way Android's built-in TTS does: the scheme is spelled and
     * the punctuation that carries meaning in an address is spoken (`https://example.com/a` becomes
     * "h t t p s colon slash slash example dot com slash a", `admin@example.com` becomes
     * "admin at example dot com"). Leaving the marks in place would let the native frontend drop
     * slashes and split the address at its periods and colon.
     */
    private fun speakAddress(url: String): String {
        val out = StringBuilder(url.length * 4)
        var index = 0
        when {
            url.startsWith("https://", ignoreCase = true) -> {
                appendUrlWord(out, "h t t p s")
                index = "https".length
            }
            url.startsWith("http://", ignoreCase = true) -> {
                appendUrlWord(out, "h t t p")
                index = "http".length
            }
            url.startsWith("ftp://", ignoreCase = true) -> {
                appendUrlWord(out, "f t p")
                index = "ftp".length
            }
            url.startsWith("www.", ignoreCase = true) -> {
                appendUrlWord(out, "w w w")
                index = "www".length
            }
        }

        while (index < url.length) {
            val c = url[index]
            when {
                c.isLetter() -> {
                    val start = index
                    while (index < url.length && url[index].isLetter()) index++
                    val word = url.substring(start, index)
                    // The host prefix is the one label Android TTS spells instead of saying as a
                    // word; "www" would otherwise be pronounced like a word by the G2P fallback.
                    appendUrlWord(out, if (word.equals("www", ignoreCase = true)) "w w w" else word)
                }
                c in '0'..'9' -> {
                    val start = index
                    while (index < url.length && url[index] in '0'..'9') index++
                    // A URL number is an identifier, not prose: read it digit by digit.
                    appendUrlWord(out, speakDigits(url.substring(start, index)))
                }
                else -> {
                    URL_SYMBOLS[c]?.let { appendUrlWord(out, it) }
                    index++
                }
            }
        }
        return out.toString()
    }

    private fun appendUrlWord(out: StringBuilder, word: String) {
        if (word.isEmpty()) return
        if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
        out.append(word)
    }

    private fun isSentencePunctuation(c: Char): Boolean = c in ".!?;:…"

    /** A dotted abbreviation and the text it is spoken as. */
    private class AbbreviationMatch(val spoken: String, val length: Int)

    /**
     * Matches a dotted abbreviation at [start] that the native frontend would otherwise break
     * apart, because it ends a sentence at every period:
     *
     * - `e.g.` -> "for example" and `i.e.` -> "that is" (the fragment "e.," was read as "ee,").
     * - dotted initialisms of 2..4 groups of at most three letters: `U.S.` -> "US", `U.K.` -> "UK",
     *   `a.m.` -> "am", `Ph.D.` -> "PhD". The joined form is a single token, so "U.S." is no longer
     *   two paused segments, and `U.S.` still becomes the letter names through the acronym pass.
     *
     * Only a run with a period *directly* after each group matches, so a real sentence end ("Wait.
     * What.") is never joined: there is whitespace between those periods and letters. Single-word
     * abbreviations such as "Mr." are left alone — [SherpaTtsEngine.splitIntoSentences] already
     * declines to split on them, and their bare form is sometimes absent from the lexicon ("St."),
     * where removing the period would spell the word letter by letter.
     */
    private fun matchAbbreviation(input: String, start: Int): AbbreviationMatch? {
        if (start > 0 && input[start - 1].isLetterOrDigit()) return null
        if (input.regionMatches(start, "e.g.", 0, 4, ignoreCase = true) && isWordEnd(input, start + 4)) {
            return AbbreviationMatch("for example", 4)
        }
        if (input.regionMatches(start, "i.e.", 0, 4, ignoreCase = true) && isWordEnd(input, start + 4)) {
            return AbbreviationMatch("that is", 4)
        }

        var index = start
        var segments = 0
        while (segments < MAX_INITIALISM_SEGMENTS && index < input.length && input[index].isLetter()) {
            var letters = 0
            while (index < input.length && input[index].isLetter() && letters < MAX_INITIALISM_SEGMENT) {
                index++
                letters++
            }
            if (index >= input.length || input[index] != '.') return null
            index++
            segments++
        }
        if (segments < 2 || !isWordEnd(input, index)) return null
        return AbbreviationMatch(input.substring(start, index).replace(".", ""), index - start)
    }

    /** Whether [index] is at or past the end of a word, so a rewrite cannot cut one in half. */
    private fun isWordEnd(input: String, index: Int): Boolean = index >= input.length || !input[index].isLetterOrDigit()

    /** Longest letter group in a dotted initialism such as "Ph.D.". */
    private const val MAX_INITIALISM_SEGMENT = 3

    /** Most dot-separated groups a dotted initialism may have ("U.S.A." has three). */
    private const val MAX_INITIALISM_SEGMENTS = 4

    /**
     * Collapses a run of sentence punctuation into one mark. Returns the exclusive end of the run
     * and the mark to emit. Adjacent dots with spaces between them count as an ellipsis, and a
     * question or exclamation mark wins over a period so "?!" reads as a question.
     */
    private fun collapseSentencePunctuation(text: String, start: Int): Pair<Int, Char> {
        var index = start
        var hasQuestion = false
        var hasExclamation = false
        var hasPeriod = false
        var hasSemicolon = false
        var hasColon = false
        while (index < text.length) {
            when (text[index]) {
                '?' -> {
                    hasQuestion = true
                    index++
                }
                '!' -> {
                    hasExclamation = true
                    index++
                }
                '.', '…' -> {
                    hasPeriod = true
                    index++
                }
                ';' -> {
                    hasSemicolon = true
                    index++
                }
                ':' -> {
                    hasColon = true
                    index++
                }
                else -> {
                    // Spaces belong to the run only when they are part of a spaced ellipsis.
                    if (text[index].isWhitespace() && hasPeriod) {
                        var lookahead = index
                        while (lookahead < text.length && text[lookahead].isWhitespace()) lookahead++
                        if (lookahead < text.length && (text[lookahead] == '.' || text[lookahead] == '…')) {
                            index = lookahead
                        } else {
                            break
                        }
                    } else {
                        break
                    }
                }
            }
        }
        val punctuation = when {
            hasQuestion -> '?'
            hasExclamation -> '!'
            hasPeriod -> '.'
            hasSemicolon -> ';'
            hasColon -> ':'
            // Unreachable: every branch of the loop sets one of the flags above.
            else -> text[start]
        }
        return index to punctuation
    }

    /** A currency magnitude written after the amount, and the index just past it. */
    private class CurrencyMagnitude(val end: Int, val spoken: String)

    /**
     * Matches the magnitude after a currency amount: `k`/`K` directly after the number (`$500k`),
     * or a whole word after optional whitespace (`$5 million`, `$5million`). Only a complete word
     * matches, so `$5 millionaire` keeps its ordinary reading. Returns `null` when the amount is
     * written on its own.
     */
    private fun currencyMagnitudeAt(text: String, amountEnd: Int): CurrencyMagnitude? {
        if (amountEnd < text.length &&
            (text[amountEnd] == 'k' || text[amountEnd] == 'K') &&
            isWordEnd(text, amountEnd + 1)
        ) {
            return CurrencyMagnitude(amountEnd + 1, "thousand")
        }

        var start = amountEnd
        while (start < text.length && text[start].isWhitespace()) start++
        for (magnitude in CURRENCY_MAGNITUDES) {
            val end = start + magnitude.length
            if (end <= text.length &&
                text.regionMatches(start, magnitude, 0, magnitude.length, ignoreCase = true) &&
                isWordEnd(text, end)
            ) {
                return CurrencyMagnitude(end, magnitude)
            }
        }
        return null
    }

    /** Returns the index just past a number token (`1,234.5`), or [start] when there is none. */
    private fun numberEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && (text[i].isDigit() || (text[i] == ',' && i + 1 < text.length && text[i + 1].isDigit()))) {
            i++
        }
        if (i + 1 < text.length && text[i] == '.' && text[i + 1].isDigit()) {
            i++
            while (i < text.length && text[i].isDigit()) i++
        }
        return i
    }

    private fun ordinalSuffixAt(text: String, index: Int): String? {
        if (index + 2 > text.length) return null
        val suffix = text.substring(index, minOf(index + 2, text.length)).lowercase(Locale.ROOT)
        if (suffix !in setOf("st", "nd", "rd", "th")) return null
        val after = index + 2
        if (after < text.length && text[after].isLetter()) return null
        return suffix
    }

    /** Whether a plural "s" directly follows the number token, as in `2000s` or `5s`. */
    private fun isPluralAt(text: String, index: Int): Boolean {
        if (index >= text.length || text[index] != 's') return false
        return index + 1 >= text.length || !text[index + 1].isLetter()
    }

    /**
     * Whether [token] is a day of the month (`23` in "April 23"). Only a 1..31 that follows a month
     * name qualifies, which reads ordinary dates naturally without a date parser. A year such as
     * "March 2026" is too long to match and keeps its own rule.
     */
    private fun isMonthDay(text: String, start: Int, token: String): Boolean {
        if (token.length > 2 || !token.all { it.isDigit() }) return false
        val day = token.toIntOrNull() ?: return false
        if (day !in 1..31) return false
        var index = start - 1
        while (index >= 0 && text[index].isWhitespace()) index--
        if (index < 0 || !text[index].isLetter()) return false
        val wordEnd = index + 1
        while (index >= 0 && text[index].isLetter()) index--
        return text.substring(index + 1, wordEnd).lowercase(Locale.ROOT) in MONTH_NAMES
    }

    /**
     * Whether [token] is plausibly a year: four digits in [YEAR_MIN]..[YEAR_MAX] that are not
     * behind a currency sign, not a percentage and not glued to a unit (`1968px`). Decimals,
     * percentages and thousands separators never reach the year reading.
     */
    private fun isYear(text: String, start: Int, token: String): Boolean {
        if (token.length != 4 || !token.all { it.isDigit() }) return false
        val value = token.toIntOrNull() ?: return false
        if (value !in YEAR_MIN..YEAR_MAX) return false
        val end = start + token.length
        if (end < text.length && (text[end].isLetter() || text[end] == '%')) return false
        return start == 0 || text[start - 1] != '$'
    }

    /**
     * Speaks a four-digit year the way English does: `1968` -> "nineteen sixty-eight", `2017` ->
     * "twenty seventeen", `1900` -> "nineteen hundred". 1000..1009 and 2000..2009 keep the thousand
     * form, because "ten oh eight" and "twenty oh eight" are not how English says those years.
     */
    private fun speakYear(value: Int): String {
        if (value < 1010 || value in 2000..2009) {
            val head = if (value < 2000) "one thousand" else "two thousand"
            val tail = value % 1000
            return if (tail == 0) head else "$head ${ones[tail]}"
        }
        val high = value / 100
        val low = value % 100
        return when {
            low == 0 -> "${belowHundred(high)} hundred"
            low < 10 -> "${belowHundred(high)} oh ${ones[low]}"
            else -> "${belowHundred(high)} ${belowHundred(low)}"
        }
    }

    /**
     * Reads a numeric plural. A decade keeps its year reading and is pluralized like an English
     * noun (`1990s` -> "nineteen nineties", `2010s` -> "twenty tens", `2000s` -> "two thousands",
     * `20s` -> "twenties"); anything else glues the "s" to the last number word (`5s` -> "fives")
     * so the native tokenizer never sees a lone "s" and says "ess". There is no dictionary here to
     * check whether the glued form is a word; keeping the letter attached is what prevents the
     * stray "ess" either way.
     */
    private fun speakPlural(token: String): String {
        val value = token.toIntOrNull() ?: return speakNumber(token) + "s"
        val words = when {
            value % 10 == 0 && value in 10..99 -> belowHundred(value)
            value in YEAR_MIN..YEAR_MAX && token.length == 4 -> speakYear(value)
            else -> speakNumber(token)
        }
        return pluralizeLastWord(words)
    }

    /** `nineteen ninety` -> "nineteen nineties", `two thousand` -> "two thousands". */
    private fun pluralizeLastWord(words: String): String {
        val splitAt = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-'))
        val head = if (splitAt >= 0) words.substring(0, splitAt + 1) else ""
        val last = if (splitAt >= 0) words.substring(splitAt + 1) else words
        val plural = when {
            last.endsWith("y") -> last.dropLast(1) + "ies"
            last.endsWith("s") || last.endsWith("x") -> last + "es"
            else -> last + "s"
        }
        return head + plural
    }

    private fun speakNumber(token: String): String {
        val hasSeparators = token.contains(',')
        val (integralText, fractionText) = token.split('.', limit = 2).let {
            it[0].replace(",", "") to it.getOrNull(1).orEmpty()
        }
        val integral = integralText.toLongOrNull() ?: return speakDigits(integralText)
        val integralWords = when {
            integralText.length > 4 && !hasSeparators -> speakDigits(integralText)
            else -> numberToWords(integral)
        }
        val trimmedFraction = fractionText.trimEnd('0')
        return if (trimmedFraction.isEmpty()) {
            integralWords
        } else {
            "$integralWords point ${speakDigits(trimmedFraction)}"
        }
    }

    private fun speakOrdinal(token: String): String {
        val value = token.replace(",", "").toLongOrNull() ?: return "number ${speakDigits(token)}"
        return ordinalOf(numberToWords(value))
    }

    private fun ordinalOf(words: String): String {
        val splitAt = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-'))
        val head = if (splitAt >= 0) words.substring(0, splitAt + 1) else ""
        val last = if (splitAt >= 0) words.substring(splitAt + 1) else words
        return head + (ordinalIrregulars[last] ?: last + "th")
    }

    private fun speakDigits(digits: String): String = digits.map { ones[it.digitToInt()] }.joinToString(" ")

    private fun numberToWords(value: Long): String {
        if (value == 0L) return "zero"
        if (value < 0L) return "minus " + numberToWords(-value)

        val parts = mutableListOf<String>()
        var rest = value
        for ((scaleValue, scaleName) in scales) {
            if (rest >= scaleValue) {
                parts += "${numberToWords(rest / scaleValue)} $scaleName"
                rest %= scaleValue
            }
        }
        if (rest >= 100L) {
            parts += "${ones[(rest / 100L).toInt()]} hundred"
            rest %= 100L
        }
        if (rest > 0L) parts += belowHundred(rest.toInt())
        return parts.joinToString(" ")
    }

    private fun belowHundred(value: Int): String = when {
        value < 20 -> ones[value]
        value % 10 == 0 -> tens[value / 10]
        else -> "${tens[value / 10]}-${ones[value % 10]}"
    }
}
