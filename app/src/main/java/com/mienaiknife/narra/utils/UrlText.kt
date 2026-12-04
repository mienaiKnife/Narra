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
package com.mienaiknife.narra.utils

import java.net.URI

/**
 * Finds URL-like text and extracts the host that should be spoken for it.
 *
 * The same pattern is used by the rich-text shortening pass and by the on-device speech
 * normalizer, so a URL that is not shortened is still recognized by the TTS fallback.
 */
internal object UrlText {
    data class Match(
        val start: Int,
        val end: Int,
        val text: String,
    )

    private val URL = Regex(
        "(?i)\\b(?:" +
            "(?:https?://|ftp://|www\\.)[^\\s<>\"'`]+" +
            "|(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}(?::\\d+)?(?:[/?#][^\\s<>\"'`]*)?)",
    )

    /**
     * A stricter matcher used when looking for URLs in ordinary prose. A bare `README.md` or
     * `package.json` looks like a host but is a file name, so a scheme-less match must also have a
     * path, query or fragment; explicit schemes and `www.` are always URLs.
     */
    private val URL_WITHOUT_BARE_DOMAIN = Regex(
        "(?i)\\b(?:" +
            "(?:https?://|ftp://|www\\.)[^\\s<>\"'`]+" +
            "|(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}(?::\\d+)?[/?#][^\\s<>\"'`]*)",
    )

    /** Every URL-like span, with trailing sentence punctuation and unmatched brackets trimmed. */
    fun findAll(
        input: String,
        allowBareDomains: Boolean = true,
    ): List<Match> {
        val pattern = if (allowBareDomains) URL else URL_WITHOUT_BARE_DOMAIN
        return pattern.findAll(input)
            .mapNotNull { match ->
                val start = match.range.first
                val end = trimEnd(input, start, match.range.last + 1)
                if (end <= start) null else Match(start, end, input.substring(start, end))
            }
            .toList()
    }

    /** Whether [text] is a single URL, ignoring surrounding whitespace. */
    fun isUrl(
        text: String,
        allowBareDomains: Boolean = false,
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val match = findAll(trimmed, allowBareDomains).singleOrNull() ?: return false
        return match.start == 0 && match.end == trimmed.length
    }

    /**
     * The host to announce for [url], or `null` when no host can be parsed. Accepts scheme-less
     * addresses such as `example.com/path`, and always drops `www.`, credentials, port, path,
     * query and fragment.
     */
    fun host(url: String): String? {
        val hadScheme = url.contains("://") || url.startsWith("//")
        val candidate =
            when {
                url.startsWith("//") -> "https:$url"
                hadScheme -> url
                else -> "https://$url"
            }
        val host =
            try {
                URI(candidate).host
            } catch (_: Exception) {
                null
            } ?: return null
        if (host.none { it.isLetterOrDigit() }) return null
        // A scheme-less relative path such as `wiki/Kubernetes` parses as a host; require a dot so
        // it is not announced as a domain.
        if (!hadScheme && '.' !in host) return null
        val withoutWww = if (host.startsWith("www.", ignoreCase = true)) host.substring(4) else host
        return withoutWww.ifEmpty { null }
    }

    private fun trimEnd(input: String, start: Int, end: Int): Int {
        var trimmed = end
        while (trimmed > start) {
            val last = input[trimmed - 1]
            if (last in ".,;:!?") {
                trimmed--
                continue
            }

            val opener =
                when (last) {
                    ')' -> '('
                    ']' -> '['
                    '}' -> '{'
                    else -> null
                }
            if (opener != null) {
                var opens = 0
                var closes = 0
                for (index in start until trimmed) {
                    if (input[index] == opener) opens++
                    if (input[index] == last) closes++
                }
                if (closes > opens) {
                    trimmed--
                    continue
                }
            }
            break
        }
        return trimmed
    }
}
