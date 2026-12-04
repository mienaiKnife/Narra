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
package com.mienaiknife.narra.domain.models

/**
 * A spoken range that stands in for a whole range of the reader's text.
 *
 * A shortened URL is the motivating case: the reader displays `https://example.com/very/long/path`
 * but the engine speaks ` link to example.com `. [ttsRange] covers the spoken announcement and
 * [originalRange] covers the original URL, so highlighting any word of the announcement highlights
 * the entire URL instead of a fragment of it.
 */
data class SpeakableReplacement(
    val ttsRange: IntRange,
    val originalRange: IntRange,
)

/**
 * Represents text that is ready for TTS synthesis, with a mapping back to the original text.
 */
data class SpeakableText(
    val text: String,
    /**
     * Maps each index in [text] back to the corresponding index in the original text.
     * If null, the mapping is identity (1:1).
     */
    val ttsToOriginalMap: IntArray? = null,
    /**
     * Spoken ranges that replace a whole original range instead of mapping character by character.
     * Highlighting should go through [mapTtsRangeToOriginal] so these expand to the full original
     * span; the per-character map cannot express that on its own.
     */
    val replacements: List<SpeakableReplacement> = emptyList(),
) {
    /**
     * Maps an index from TTS-space to Original-space.
     *
     * [ttsIndex] may be an exclusive end index (one past the last character), in which case the
     * original exclusive end is returned rather than clamping to the last character.
     */
    fun mapTtsToOriginal(ttsIndex: Int): Int {
        val map = ttsToOriginalMap ?: return ttsIndex
        if (map.isEmpty()) return 0
        if (ttsIndex >= map.size) return map.last() + 1
        return map[ttsIndex.coerceAtLeast(0)]
    }

    /**
     * Maps a TTS-space range to the original range that should be highlighted for it.
     *
     * Unlike mapping the two endpoints with [mapTtsToOriginal], this expands any overlap with a
     * [replacements] entry to that entry's whole [SpeakableReplacement.originalRange]. A word taken
     * from a shortened URL therefore highlights the full URL rather than the part of it that the
     * proportional character map happens to land on. A range that covers both normal text and a
     * replacement spans from the first mapped character to the end of the replacement.
     *
     * The returned range is empty when [ttsEnd] does not extend past [ttsStart] or when the
     * requested text is empty.
     */
    fun mapTtsRangeToOriginal(ttsStart: Int, ttsEnd: Int): IntRange {
        if (text.isEmpty()) return IntRange.EMPTY
        val start = ttsStart.coerceIn(0, text.length)
        val end = ttsEnd.coerceIn(start, text.length)
        if (end <= start) {
            val index = mapTtsToOriginal(start)
            return index until index
        }

        var originalStart = mapTtsToOriginal(start)
        var originalEnd = mapTtsToOriginal(end)
        for (replacement in replacements) {
            val overlaps = start < replacement.ttsRange.last + 1 && end > replacement.ttsRange.first
            if (!overlaps) continue
            originalStart = minOf(originalStart, replacement.originalRange.first)
            originalEnd = maxOf(originalEnd, replacement.originalRange.last + 1)
        }
        return originalStart until originalEnd
    }

    /**
     * Maps an index from Original-space to TTS-space.
     *
     * An index inside a [replacements] entry maps to the start of its spoken announcement, so
     * resuming from the middle of a shortened URL restarts at "link to ..." rather than midway
     * through the replacement.
     */
    fun mapOriginalToTts(originalIndex: Int): Int {
        replacements.firstOrNull { originalIndex in it.originalRange }?.let { return it.ttsRange.first }
        val map = ttsToOriginalMap ?: return originalIndex
        val found = map.indexOfFirst { it >= originalIndex }
        return if (found != -1) found else text.length
    }

    /**
     * Expands the reported TTS-space range to whole words, never pulling the end back to a shorter
     * word but dropping quote marks or brackets that wrap the word.
     *
     * Some engines report sub-word ranges (e.g. "92", "year", "old" for "92-year-old"), which would
     * otherwise highlight only part of the word at a time; those are widened to the containing word.
     * Ranges that already span multiple words (e.g. a date like "April 10, 2026") are preserved
     * rather than truncated to the first word.
     *
     * Words are separated by whitespace, typographic dashes, and wrapping punctuation; see
     * [isHighlightSeparatorAt]. So "photograph—annotated" expands to "photograph—" rather than
     * swallowing the next word, and `“quoted”` highlights `quoted` without the quotes.
     *
     * Returns an empty range when [ttsEnd] does not extend past [ttsStart] or when there is no word
     * at [ttsStart].
     */
    fun expandToWordRange(ttsStart: Int, ttsEnd: Int): IntRange {
        if (text.isEmpty() || ttsEnd <= ttsStart) return IntRange.EMPTY

        var anchor = ttsStart.coerceIn(0, text.length - 1)
        // If the reported range begins on a separator, move onto the next word.
        while (anchor < text.length && text.isHighlightSeparatorAt(anchor)) anchor++
        if (anchor >= text.length) return IntRange.EMPTY

        var start = anchor
        while (start > 0 && !text.isHighlightSeparatorAt(start - 1)) start--

        // Snap the end up to the end of the word containing the last reported character, but never
        // pull it back before the reported end so multi-word ranges are kept intact.
        var end = ttsEnd.coerceIn(start, text.length)
        val lastIndex = end - 1
        if (lastIndex in 0 until text.length && !text.isHighlightSeparatorAt(lastIndex)) {
            var expandedEnd = lastIndex
            while (expandedEnd < text.length && !text.isHighlightSeparatorAt(expandedEnd)) expandedEnd++
            end = expandedEnd
        }
        // Wrap punctuation the reported range already includes (a closing quote, bracket or
        // possessive apostrophe) is not part of the word. Whitespace and dashes are kept: a range
        // that ends just past a word must not shrink to the previous character.
        while (end > start && text[end - 1] in WORD_WRAPPING_PUNCTUATION) end--
        if (end <= start) {
            end = anchor
            while (end < text.length && !text.isHighlightSeparatorAt(end)) end++
        }

        return start until end
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as SpeakableText

        if (text != other.text) return false
        if (ttsToOriginalMap != null) {
            if (other.ttsToOriginalMap == null) return false
            if (!ttsToOriginalMap.contentEquals(other.ttsToOriginalMap)) return false
        } else if (other.ttsToOriginalMap != null) {
            return false
        }

        if (replacements != other.replacements) return false

        return true
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + (ttsToOriginalMap?.contentHashCode() ?: 0)
        result = 31 * result + replacements.hashCode()
        return result
    }
}

/**
 * Whether this character ends a word for per-word highlighting.
 *
 * Whitespace separates words, and so do typographic dashes (figure dash, en dash, em dash,
 * horizontal bar, and the two- and three-em dashes): a dash joins clauses rather than syllables, so
 * "photograph—annotated" must not be treated as one word. ASCII hyphens and hyphen-like characters
 * are deliberately not separators, keeping compounds such as "Ex-FTC" and "92-year-old" whole.
 *
 * Quote marks and brackets are handled by [isHighlightSeparatorAt]: brackets always delimit a word,
 * and quote marks do except between letters (`don't`, `rock’n’roll`).
 */
internal fun Char.isHighlightWordSeparator(): Boolean = isWhitespace() || this in '\u2012'..'\u2015' || this == '\u2E3A' || this == '\u2E3B'

/** Quote marks that can wrap a word (`“word”`, `'word'`, `«word»`) rather than join it. */
private const val WORD_WRAPPING_QUOTES = "'\"‘’‚‛“”„‟«»‹›"

/** Brackets that always delimit a word (`(word)`, `[word]`, `{word}`). */
private const val WORD_WRAPPING_BRACKETS = "()[]{}<>"

/** Punctuation trimmed from the outside of a highlighted word. */
private const val WORD_WRAPPING_PUNCTUATION = WORD_WRAPPING_QUOTES + WORD_WRAPPING_BRACKETS

/**
 * Whether the character at [index] separates words for per-word highlighting.
 *
 * Extends [isHighlightWordSeparator] with brackets and quote marks. Brackets always delimit a word,
 * while quote marks only separate when they wrap one: `said “hello” now` must stop at the quotes so
 * the highlight covers `hello`, but the apostrophes in `don't` and `rock’n’roll` sit between letters
 * and stay part of the word.
 */
internal fun String.isHighlightSeparatorAt(index: Int): Boolean {
    val char = this[index]
    if (char.isHighlightWordSeparator()) return true
    if (char in WORD_WRAPPING_BRACKETS) return true
    if (char !in WORD_WRAPPING_QUOTES) return false
    val joinedLeft = index > 0 && this[index - 1].isLetterOrDigit()
    val joinedRight = index + 1 < length && this[index + 1].isLetterOrDigit()
    return !(joinedLeft && joinedRight)
}

/**
 * Ranges of this string that are highlighted as individual words, in order.
 *
 * Separators are excluded from the ranges, so a paragraph whose words are joined by typographic
 * dashes yields one range per word instead of one range spanning the dash, and the quote marks
 * around a word are not highlighted with it.
 */
internal fun String.highlightWordRanges(): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var start = -1
    for (index in 0..length) {
        val isWordChar = index < length && !isHighlightSeparatorAt(index)
        when {
            isWordChar && start == -1 -> start = index
            !isWordChar && start != -1 -> {
                ranges += start until index
                start = -1
            }
        }
    }
    return ranges
}
