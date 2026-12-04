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

/**
 * Finds email addresses so they can be spoken as words ("admin at example dot com") instead of
 * being shortened to a link announcement.
 *
 * The local part may contain the characters seen in real addresses (`first.last+tag@example.com`),
 * and the domain requires at least one dot followed by a two-or-more-letter TLD, so `README.md`
 * and `@mentions` are not mistaken for addresses.
 */
internal object EmailText {
    data class Match(
        val start: Int,
        val end: Int,
        val text: String,
    )

    /**
     * The lookarounds keep a match from starting or ending in the middle of a longer token: without
     * them `foo@example.combar` would match `foo@example.com` and announce half an address.
     */
    private val EMAIL = Regex(
        "(?i)(?<![\\w.+-])[a-z0-9._%+-]+@(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}(?![\\w-])",
    )

    /** Every email address in [input], without surrounding punctuation. */
    fun findAll(input: String): List<Match> = EMAIL.findAll(input)
        .map { match ->
            val start = match.range.first
            Match(start, match.range.last + 1, input.substring(start, match.range.last + 1))
        }
        .toList()

    /** Whether [text] is a single email address, ignoring surrounding whitespace and sentence punctuation. */
    fun isEmail(text: String): Boolean {
        val trimmed = text.trim().trimEnd { it in ".,;:!?" }
        if (trimmed.isEmpty()) return false
        val match = findAll(trimmed).singleOrNull() ?: return false
        return match.start == 0 && match.end == trimmed.length
    }
}
