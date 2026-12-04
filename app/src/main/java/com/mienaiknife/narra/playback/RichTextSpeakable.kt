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
package com.mienaiknife.narra.playback

import com.mienaiknife.narra.domain.models.RichText
import com.mienaiknife.narra.domain.models.SpeakableReplacement
import com.mienaiknife.narra.domain.models.SpeakableText
import com.mienaiknife.narra.utils.EmailText
import com.mienaiknife.narra.utils.LanguageUtils
import com.mienaiknife.narra.utils.UrlText

/**
 * Converts a [RichText] into [SpeakableText], replacing footnotes with spaces and, when
 * [shortenLinks] is set, announcing URL-like text as `link to <host>` instead of reading the whole
 * address. The host keeps no scheme, `www.`, port, path, query or fragment. Email addresses are the
 * exception: they are left in the text so the engine reads "admin at example dot com" rather than
 * announcing "link to example.com".
 *
 * Replacements can change the text length, so the returned [SpeakableText] carries an explicit
 * character map back to the original paragraph. That keeps word highlighting and saved playback
 * positions pointing at the reader's text. Link replacements are also recorded as whole-span
 * replacements so any spoken word from an announcement highlights the entire original URL instead
 * of a slice of it.
 *
 * @param linkToFormat localized format string used to announce a shortened link, e.g. " link to %s ".
 */
fun RichText.toSpeakableText(
    linkToFormat: String,
    shortenLinks: Boolean = true,
): SpeakableText {
    val replacements = mutableListOf<Replacement>()
    val occupied = mutableListOf<IntRange>()

    // Footnotes are replaced with spaces so they keep their original length and never become a
    // spoken word ("[1]" would otherwise be read as a number).
    spans.filter { it.isFootnote }.forEach { span ->
        val start = span.start.coerceIn(0, text.length)
        val end = span.end.coerceIn(start, text.length)
        if (start >= end) return@forEach
        occupied += start until end
        replacements += Replacement(start, end, " ".repeat(end - start))
    }

    if (shortenLinks) {
        // A link whose visible text is itself a URL is the original case for "link to host". Keep
        // descriptive link text such as "Click here" untouched, and cover the whole span even when
        // it is not shortened so the raw-URL pass does not process it twice.
        spans.filter { it.link != null }.forEach { span ->
            val start = span.start.coerceIn(0, text.length)
            val end = span.end.coerceIn(start, text.length)
            if (start >= end) return@forEach
            occupied += start until end

            val visible = text.substring(start, end).trim()
            val destinationHost = span.link?.let { UrlText.host(it) }
            val visibleHost = UrlText.host(visible)
            // A link is URL-like when its visible text has a path or scheme, or when it is exactly
            // the destination host (`example.com` -> `https://example.com`). A file name such as
            // `README.md` pointing at GitHub is descriptive text, not a URL. An email address also
            // resolves to the destination host (`admin@example.com` and `mailto:admin@example.com`
            // share `example.com`), but it must stay readable as an address instead of being
            // announced as "link to example.com".
            val isUrlLike =
                !EmailText.isEmail(visible) &&
                    (UrlText.isUrl(visible) || (visibleHost != null && visibleHost == destinationHost))
            if (!isUrlLike) return@forEach

            val host = destinationHost ?: visibleHost ?: return@forEach
            val replacement = formattedLink(linkToFormat, host) ?: return@forEach
            replacements += Replacement(start, end, replacement, atomic = true)
        }

        // Email addresses are not shortened, but they are marked occupied here so the raw-URL pass
        // below cannot mistake the domain inside an address for a link.
        EmailText.findAll(text).forEach { match ->
            occupied += match.start until match.end
        }

        // URLs that appear as ordinary body text are not links, but they should sound the same as
        // URL-like link text rather than being read slash by slash. Bare `file.txt`-style strings
        // are left alone here; they are usually names, not web addresses.
        UrlText.findAll(text, allowBareDomains = false).forEach { match ->
            if (occupied.any { it.first < match.end && it.last + 1 > match.start }) return@forEach
            val host = UrlText.host(match.text) ?: return@forEach
            val replacement = formattedLink(linkToFormat, host) ?: return@forEach
            replacements += Replacement(match.start, match.end, replacement, atomic = true)
        }
    }

    replacements.sortBy { it.start }
    val accepted = mutableListOf<Replacement>()
    var lastEnd = 0
    for (replacement in replacements) {
        // Spans should not overlap; if they do, keep the first one rather than producing a map that
        // crosses itself.
        if (replacement.start < lastEnd) continue
        accepted += replacement
        lastEnd = replacement.end
    }

    val speech = StringBuilder(text.length + 16)
    val originalByChar = ArrayList<Int>(text.length + 16)
    val announcedRanges = mutableListOf<AnnouncedRange>()
    var cursor = 0
    for (replacement in accepted) {
        for (index in cursor until replacement.start) {
            speech.append(text[index])
            originalByChar.add(index)
        }
        val speechStart = speech.length
        appendReplacement(speech, originalByChar, replacement)
        if (replacement.atomic && speech.length > speechStart) {
            announcedRanges += AnnouncedRange(speechStart, speech.length, replacement.start until replacement.end)
        }
        cursor = replacement.end
    }
    for (index in cursor until text.length) {
        speech.append(text[index])
        originalByChar.add(index)
    }

    val (transliterated, transliterationMap) = LanguageUtils.transliterateWithMapping(speech.toString())
    val lastOriginalIndex = text.lastIndex.coerceAtLeast(0)
    val ttsToOriginal =
        IntArray(transliterated.length) { index ->
            val speechIndex = transliterationMap.getOrElse(index) { index }
            if (speechIndex in originalByChar.indices) {
                originalByChar[speechIndex]
            } else {
                lastOriginalIndex
            }
        }
    // Transliteration can change the length of everything before a replacement, so convert the
    // speech-space announced ranges into TTS-space ranges before publishing them.
    val ttsReplacements =
        announcedRanges.mapNotNull { range ->
            val ttsStart = firstTransliteratedIndexAtOrAfter(transliterationMap, range.speechStart)
            val ttsEnd = firstTransliteratedIndexAtOrAfter(transliterationMap, range.speechEnd)
            if (ttsEnd <= ttsStart) {
                null
            } else {
                SpeakableReplacement(ttsStart until ttsEnd, range.originalRange)
            }
        }
    return SpeakableText(transliterated, ttsToOriginal, ttsReplacements)
}

private data class Replacement(
    val start: Int,
    val end: Int,
    val text: String,
    /** Whether any spoken word from this replacement should highlight the whole original range. */
    val atomic: Boolean = false,
)

/** A replacement's position in the un-transliterated speech text, plus the span it stands for. */
private data class AnnouncedRange(
    val speechStart: Int,
    val speechEnd: Int,
    val originalRange: IntRange,
)

/** First index in [transliterationMap] whose source speech index is at or past [speechIndex]. */
private fun firstTransliteratedIndexAtOrAfter(
    transliterationMap: IntArray,
    speechIndex: Int,
): Int {
    var low = 0
    var high = transliterationMap.size
    while (low < high) {
        val mid = (low + high) / 2
        if (transliterationMap[mid] < speechIndex) low = mid + 1 else high = mid
    }
    return low
}

/**
 * Appends [replacement] while mapping each output character proportionally across the original
 * range. The proportional mapping keeps every highlight inside the URL or footnote that was
 * replaced, even when the replacement is longer than the original.
 */
private fun appendReplacement(
    speech: StringBuilder,
    originalByChar: MutableList<Int>,
    replacement: Replacement,
) {
    if (replacement.text.isEmpty()) return
    val replacedLength = replacement.end - replacement.start
    for ((index, char) in replacement.text.withIndex()) {
        speech.append(char)
        val offset =
            if (replacedLength <= 1) {
                0
            } else {
                (index * replacedLength) / replacement.text.length
            }
        originalByChar.add(replacement.start + offset.coerceIn(0, replacedLength - 1))
    }
}

private fun formattedLink(
    linkToFormat: String,
    host: String,
): String? = try {
    linkToFormat.format(host)
} catch (_: Exception) {
    null
}
