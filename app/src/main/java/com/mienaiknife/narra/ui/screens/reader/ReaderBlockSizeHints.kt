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
package com.mienaiknife.narra.ui.screens.reader

import com.mienaiknife.narra.domain.models.ContentBlock
import kotlin.math.ceil

/** Character count of a block's rendered text, including emphasis and link labels. */
private val ContentBlock.characterCount: Int
    get() = text.length

/** A line of body text at the default width and font size. */
private const val CharactersPerLine = 38f

/** Block padding plus the spacer that follows every block in [ReaderContentList]. */
private const val BlockOverheadLines = 0.9f

/** The gap and the larger type that precede a heading. */
private const val HeadingSpacingLines = 2.4f

/** Rules, table rows and images do not scale with the text, so they get fixed estimates. */
private const val RuleLines = 2.2f
private const val TableRowLines = 2f
private const val ImageLines = 6f

/**
 * Relative height of a reader block, in body-text lines.
 *
 * The reader mixes blocks whose heights differ by an order of magnitude, so the scrollbar cannot
 * estimate the blocks it has not laid out yet from a single average (see
 * [com.mienaiknife.narra.ui.components.NarraScrollbar]). Only the ratios between these hints
 * matter: the scrollbar calibrates them against the blocks it has already measured.
 */
internal fun ContentBlock.estimatedHeightHint(): Float = when (this) {
    is ContentBlock.Paragraph -> lineCount() + BlockOverheadLines
    is ContentBlock.BlockQuote -> lineCount() + BlockOverheadLines
    is ContentBlock.Heading -> lineCount() * 1.6f + BlockOverheadLines + HeadingSpacingLines
    is ContentBlock.Table -> rows.size.coerceAtLeast(1) * TableRowLines + BlockOverheadLines
    is ContentBlock.HorizontalRule -> RuleLines
    is ContentBlock.Image -> ImageLines
}

private fun ContentBlock.lineCount(): Float = ceil(characterCount / CharactersPerLine).coerceAtLeast(1f)
