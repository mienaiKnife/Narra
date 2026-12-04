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

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mienaiknife.narra.R
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.models.ContentBlock
import com.mienaiknife.narra.domain.models.isHighlightSeparatorAt
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing
import com.mienaiknife.narra.ui.utils.toAnnotatedString
import com.mienaiknife.narra.ui.viewmodels.ReaderUiState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

private data class CenteringTarget(
    val paragraphIndex: Int,
    val wordRange: IntRange?,
    val wordY: Float,
    val wordYIndex: Int,
    val isFollowing: Boolean,
    val topPadding: Dp,
)

@Composable
fun ReaderContentList(
    article: Article,
    blocks: List<ContentBlock>,
    uiState: ReaderUiState,
    scrollState: LazyListState,
    readerFontFamily: FontFamily,
    readerFontSize: Float,
    lineSpacing: Float,
    topPadding: Dp,
    bottomPadding: Dp,
    isFollowing: Boolean,
    onFollowingChange: (Boolean) -> Unit,
    onControlsVisibleChange: (Boolean) -> Unit,
    onInteractionTrigger: () -> Unit,
    onSeekToWord: (Int, IntRange) -> Unit,
) {
    var isInitialScroll by remember(article.id) { mutableStateOf(true) }
    var currentWordYInItem by remember(article.id) { mutableFloatStateOf(0f) }
    var currentWordYIndex by remember(article.id) { mutableIntStateOf(-1) }

    val density = LocalDensity.current
    val spacing = LocalNarraSpacing.current
    val verticalPaddingPx = with(density) { 4.dp.toPx() }

    val latestUiState by rememberUpdatedState(uiState)
    val latestIsFollowing by rememberUpdatedState(isFollowing)
    // The content padding grows once the top bar has been measured, so the centring maths has to
    // read the current padding instead of the one captured when the effect started.
    val latestTopPadding by rememberUpdatedState(topPadding)

    val isDragged by scrollState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(isDragged) {
        if (isDragged) {
            onFollowingChange(false)
            onControlsVisibleChange(true)
            onInteractionTrigger()
        }
    }

    LaunchedEffect(Unit) {
        // Observe centering inputs (including the measured word offset) through a conflated flow
        // instead of keying a LaunchedEffect on the measured value, which restarted the effect on
        // every layout pass.
        snapshotFlow {
            CenteringTarget(
                paragraphIndex = latestUiState.currentParagraphIndex,
                wordRange = latestUiState.currentWordRange,
                wordY = currentWordYInItem,
                wordYIndex = currentWordYIndex,
                isFollowing = latestIsFollowing,
                topPadding = latestTopPadding,
            )
        }
            .distinctUntilChanged()
            .collectLatest { target ->
                if (!target.isFollowing) return@collectLatest

                val layoutInfo = scrollState.layoutInfo
                val viewportHeight = layoutInfo.viewportSize.height
                if (viewportHeight <= 0) return@collectLatest

                val targetViewportY = viewportHeight * 0.5f
                val visibleItem = layoutInfo.visibleItemsInfo.find { it.index == target.paragraphIndex }

                // Only use the measurement if it's for the current paragraph
                val wordY = if (target.wordYIndex == target.paragraphIndex) target.wordY else 0f

                // Calculate the scroll offset to center the word. The list's top content padding
                // shifts items down by topPadding, so it must be included for every index:
                // itemOnScreenY = -scrollOffset + topPadding + wordY.
                val topPaddingPx = with(density) { target.topPadding.toPx() }
                val targetScrollOffset = (topPaddingPx + wordY - targetViewportY).toInt()

                // A positive offset scrolls the current paragraph up, and the list paints under
                // the top bar, so its first line would be clipped by the bar. While the opening
                // position is still being settled, keep the paragraph's top at the content padding
                // unless the word would otherwise end up behind the playback controls. Once the
                // settle is done, playback keeps centring the current word as before.
                val bottomOfReadingAreaPx = viewportHeight - with(density) { bottomPadding.toPx() }
                val settleScrollOffset =
                    if (targetScrollOffset > 0 && topPaddingPx + wordY <= bottomOfReadingAreaPx) {
                        0
                    } else {
                        targetScrollOffset
                    }

                if (visibleItem != null && target.wordYIndex == target.paragraphIndex) {
                    val currentWordViewportY = visibleItem.offset - layoutInfo.viewportStartOffset + wordY
                    val delta = currentWordViewportY - targetViewportY

                    if (kotlin.math.abs(delta) > with(density) { 2.dp.toPx() }) {
                        if (isInitialScroll) {
                            scrollState.scrollToItem(target.paragraphIndex, settleScrollOffset)
                            if (wordY > 0) isInitialScroll = false
                        } else {
                            scrollState.animateScrollBy(
                                value = delta,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessLow,
                                ),
                            )
                        }
                    } else if (isInitialScroll && wordY > 0) {
                        isInitialScroll = false
                    }
                } else {
                    if (isInitialScroll) {
                        scrollState.scrollToItem(target.paragraphIndex, settleScrollOffset)
                        if (wordY > 0) {
                            isInitialScroll = false
                        }
                    } else {
                        scrollState.animateScrollToItem(target.paragraphIndex, targetScrollOffset)
                    }
                }
            }
    }

    // TalkBack hears the article's progress as a percentage. Read it from the playback position,
    // which is the source the reader's own progress bar uses; the stored article progress is only
    // as fresh as the last persistence, so it is the fallback until the player reports a duration.
    val completionPercent = remember(uiState.currentPosition, uiState.duration, article.progress) {
        val progress = if (uiState.duration > 0) {
            uiState.currentPosition.toFloat() / uiState.duration.toFloat()
        } else {
            article.progress ?: 0f
        }
        (progress * 100).toInt().coerceIn(0, 100)
    }
    val articleSemanticsDesc = pluralStringResource(
        R.plurals.home_article_semantics_desc,
        completionPercent,
        article.title,
        article.source,
        completionPercent,
    )

    LazyColumn(
        state = scrollState,
        modifier = Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = articleSemanticsDesc
            },
        contentPadding = PaddingValues(
            top = topPadding,
            bottom = bottomPadding,
            start = spacing.readerHorizontal,
            end = spacing.readerHorizontal,
        ),
    ) {
        // Blocks are only replaced wholesale when the article changes, so their position is a stable
        // key; the block type is the content type so Compose can reuse an item across type changes.
        itemsIndexed(
            items = blocks,
            key = { index, _ -> index },
            contentType = { _, block -> block::class },
        ) { index, block ->
            val isHeading = block is ContentBlock.Heading
            val isCurrentParagraph = index == uiState.currentParagraphIndex

            if (isHeading && index > 0) {
                Spacer(modifier = Modifier.height(((32 + 16 * (lineSpacing - 1)) * lineSpacing).dp))
            }

            val colorScheme = MaterialTheme.colorScheme
            // Only the paragraph being spoken follows the word; every other visible item receives
            // null, so the per-word state change cannot invalidate its remembered text.
            val activeWordRange = if (isCurrentParagraph) uiState.currentWordRange else null

            // RichText -> AnnotatedString and the link colour do not depend on the spoken word, so
            // they are remembered on the content and the palette instead of being rebuilt per tick.
            val baseAnnotatedString = remember(block.text, colorScheme.primary) {
                val plainText = block.text.toAnnotatedString()
                buildAnnotatedString {
                    append(plainText)
                    plainText
                        .getStringAnnotations("link", 0, plainText.length)
                        .forEach { link ->
                            addStyle(SpanStyle(color = colorScheme.primary), link.start, link.end)
                        }
                }
            }

            // Links under the word highlight switch to onSurface for contrast with the highlight
            // background. Only the current paragraph's range is part of the key, so the other
            // paragraphs keep the same instance across word changes.
            val annotatedString = remember(baseAnnotatedString, activeWordRange, colorScheme.onSurface) {
                if (activeWordRange == null) {
                    baseAnnotatedString
                } else {
                    buildAnnotatedString {
                        append(baseAnnotatedString)
                        baseAnnotatedString
                            .getStringAnnotations("link", 0, baseAnnotatedString.length)
                            .forEach { link ->
                                val intersectStart = maxOf(link.start, activeWordRange.first)
                                val intersectEnd = minOf(link.end, activeWordRange.last + 1)
                                if (intersectStart < intersectEnd) {
                                    addStyle(SpanStyle(color = colorScheme.onSurface), intersectStart, intersectEnd)
                                }
                            }
                    }
                }
            }

            val baseLineHeight = readerFontSize * 1.6f
            val baseStyle = when (block) {
                is ContentBlock.Heading -> {
                    val scaleFactor = readerFontSize / 18f
                    when (block.level) {
                        1 -> MaterialTheme.typography.headlineLarge.copy(fontSize = (34 * scaleFactor).sp, lineHeight = (42 * scaleFactor).sp)
                        2 -> MaterialTheme.typography.headlineMedium.copy(fontSize = (30 * scaleFactor).sp, lineHeight = (38 * scaleFactor).sp)
                        else -> MaterialTheme.typography.headlineSmall.copy(fontSize = (26 * scaleFactor).sp, lineHeight = (34 * scaleFactor).sp)
                    }.copy(color = MaterialTheme.colorScheme.onBackground, fontFamily = readerFontFamily)
                }
                is ContentBlock.BlockQuote -> MaterialTheme.typography.bodyLarge.copy(
                    lineHeight = (baseLineHeight * lineSpacing).sp,
                    fontSize = readerFontSize.sp,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                    fontFamily = readerFontFamily,
                )
                else -> MaterialTheme.typography.bodyLarge.copy(
                    lineHeight = (baseLineHeight * lineSpacing).sp,
                    fontSize = readerFontSize.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontFamily = readerFontFamily,
                )
            }

            val paragraphContentDesc = stringResource(R.string.reader_paragraph_semantics, index + 1, blocks.size)
            val paragraphSemantics = Modifier.semantics {
                contentDescription = paragraphContentDesc
            }

            when (block) {
                is ContentBlock.Image -> {
                    // Alt text is announced but never drawn, so an image has no word to highlight.
                    // Its block background is the only playback marker available while it is read.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .then(paragraphSemantics)
                            .then(if (isCurrentParagraph) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)) else Modifier)
                            .onGloballyPositioned { coords ->
                                if (isCurrentParagraph) {
                                    currentWordYInItem = coords.size.height / 2f
                                    currentWordYIndex = index
                                }
                            },
                    ) {
                        AsyncImage(
                            model = block.url,
                            contentDescription = block.altText ?: stringResource(R.string.reader_article_image_desc),
                            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
                is ContentBlock.HorizontalRule -> {
                    HorizontalDivider(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp, horizontal = 32.dp),
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                is ContentBlock.Table -> {
                    TableItem(
                        table = block,
                        baseStyle = baseStyle,
                        isCurrentParagraph = isCurrentParagraph,
                        currentWordRange = activeWordRange,
                        modifier = paragraphSemantics,
                        onMeasureWordY = { y ->
                            currentWordYInItem = y + verticalPaddingPx
                            currentWordYIndex = index
                        },
                    )
                }
                is ContentBlock.BlockQuote -> {
                    BlockQuoteItem(
                        annotatedString = annotatedString,
                        baseStyle = baseStyle,
                        paragraphIndex = index,
                        isCurrentParagraph = isCurrentParagraph,
                        currentWordRange = activeWordRange,
                        modifier = paragraphSemantics,
                        onSeekToWord = { pIdx, range ->
                            onSeekToWord(pIdx, range)
                            onFollowingChange(true)
                        },
                        onMeasureWordY = { y ->
                            currentWordYInItem = y
                            currentWordYIndex = index
                        },
                        verticalPaddingPx = verticalPaddingPx,
                    )
                }
                else -> {
                    ParagraphItem(
                        annotatedString = annotatedString,
                        baseStyle = baseStyle,
                        paragraphIndex = index,
                        isCurrentParagraph = isCurrentParagraph,
                        currentWordRange = activeWordRange,
                        modifier = paragraphSemantics,
                        onSeekToWord = { pIdx, range ->
                            onSeekToWord(pIdx, range)
                            onFollowingChange(true)
                        },
                        onMeasureWordY = { y ->
                            val isHeadingWithSpacer = block is ContentBlock.Heading && index > 0
                            val headingSpacing = (32 + 16 * (lineSpacing - 1)) * lineSpacing
                            val headingSpacerPx = with(density) { headingSpacing.dp.toPx() }
                            val internalOffset = (if (isHeadingWithSpacer) headingSpacerPx else 0f) + verticalPaddingPx
                            currentWordYInItem = y + internalOffset
                            currentWordYIndex = index
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.height(((16 + 8 * (lineSpacing - 1)) * lineSpacing).dp))
        }
        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
fun TableItem(
    table: ContentBlock.Table,
    baseStyle: TextStyle,
    isCurrentParagraph: Boolean,
    currentWordRange: IntRange?,
    modifier: Modifier = Modifier,
    onMeasureWordY: (Float) -> Unit,
) {
    val scrollState = rememberScrollState()
    val columnCount = table.rows.maxOfOrNull { it.size } ?: 0
    val columnWidth = 140.dp
    val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
    val fontSizePx = with(LocalDensity.current) { baseStyle.fontSize.toPx() }
    val cellStartOffsets = remember(table) { table.cellStartOffsets() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(modifier)
            .then(if (isCurrentParagraph) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)) else Modifier)
            .padding(vertical = 8.dp)
            .horizontalScroll(scrollState),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .onGloballyPositioned { coords ->
                    if (isCurrentParagraph) {
                        onMeasureWordY(coords.size.height / 2f)
                    }
                }
                .width(columnWidth * columnCount.toFloat()),
        ) {
            table.rows.forEachIndexed { rowIndex, row ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (column in 0 until columnCount) {
                        val cell = row.getOrNull(column)
                        val cellStart = cellStartOffsets.getOrNull(rowIndex)?.getOrNull(column)
                        val cellWordRange = cell?.let {
                            tableWordRangeInCell(currentWordRange, cellStart, it.text.length)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(4.dp)
                                .then(
                                    if (cell?.isHeader == true) {
                                        Modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(8.dp),
                        ) {
                            if (cell != null) {
                                val cellText = remember(cell.text) { cell.text.toAnnotatedString() }
                                TableCellText(
                                    text = cellText,
                                    style = if (cell.isHeader) baseStyle.copy(fontWeight = FontWeight.Bold) else baseStyle,
                                    wordRange = cellWordRange,
                                    highlightColor = highlightColor,
                                    fontSizePx = fontSizePx,
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            }
        }
    }
}

/** The part of a table-wide [wordRange] that falls inside a cell starting at [cellStart]. */
private fun tableWordRangeInCell(wordRange: IntRange?, cellStart: Int?, cellLength: Int): IntRange? {
    if (wordRange == null || cellStart == null || wordRange.isEmpty() || cellLength <= 0) return null
    val cellEnd = cellStart + cellLength
    if (wordRange.first >= cellEnd || wordRange.last < cellStart) return null
    val first = maxOf(wordRange.first, cellStart) - cellStart
    val last = minOf(wordRange.last, cellEnd - 1) - cellStart
    return first..last
}

@Composable
private fun TableCellText(
    text: AnnotatedString,
    style: TextStyle,
    wordRange: IntRange?,
    highlightColor: Color,
    fontSizePx: Float,
) {
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        style = style,
        onTextLayout = { layoutResult = it },
        modifier = Modifier.wordHighlight(
            isCurrentParagraph = true,
            currentWordRange = wordRange,
            layoutResult = layoutResult,
            highlightColor = highlightColor,
            fontSizePx = fontSizePx,
        ),
    )
}

@Composable
fun BlockQuoteItem(
    annotatedString: AnnotatedString,
    baseStyle: TextStyle,
    paragraphIndex: Int,
    isCurrentParagraph: Boolean,
    currentWordRange: IntRange?,
    modifier: Modifier = Modifier,
    onSeekToWord: (Int, IntRange) -> Unit,
    onMeasureWordY: (Float) -> Unit,
    verticalPaddingPx: Float,
) {
    val accentColor = MaterialTheme.colorScheme.primary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(modifier)
            .then(if (isCurrentParagraph) Modifier.background(accentColor.copy(alpha = 0.15f)) else Modifier)
            .padding(vertical = 4.dp)
            .drawBehind {
                drawRect(
                    color = accentColor,
                    size = Size(4.dp.toPx(), size.height),
                )
            }
            .padding(start = 20.dp),
    ) {
        HighlightableParagraphText(
            annotatedString = annotatedString,
            baseStyle = baseStyle,
            paragraphIndex = paragraphIndex,
            isCurrentParagraph = isCurrentParagraph,
            activeWordRange = currentWordRange,
            onSeekToWord = onSeekToWord,
            // The quote's vertical padding sits above the text inside the row, so the measured
            // word position has to include it to stay aligned with the container.
            onMeasureWordY = { y -> onMeasureWordY(y + verticalPaddingPx) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun ParagraphItem(
    annotatedString: AnnotatedString,
    baseStyle: TextStyle,
    paragraphIndex: Int,
    isCurrentParagraph: Boolean,
    currentWordRange: IntRange?,
    modifier: Modifier = Modifier,
    onSeekToWord: (Int, IntRange) -> Unit,
    onMeasureWordY: (Float) -> Unit,
) {
    HighlightableParagraphText(
        annotatedString = annotatedString,
        baseStyle = baseStyle,
        paragraphIndex = paragraphIndex,
        isCurrentParagraph = isCurrentParagraph,
        activeWordRange = currentWordRange,
        onSeekToWord = onSeekToWord,
        onMeasureWordY = onMeasureWordY,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .then(modifier)
            .then(if (isCurrentParagraph) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)) else Modifier)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * The body shared by [ParagraphItem] and [BlockQuoteItem]: the styled text with its word
 * highlight, tap-to-seek, long-press-a-link and the link dropdown. The visual container - plain
 * block or accent bar - belongs to the caller and arrives through [modifier].
 */
@Composable
private fun HighlightableParagraphText(
    annotatedString: AnnotatedString,
    baseStyle: TextStyle,
    paragraphIndex: Int,
    isCurrentParagraph: Boolean,
    activeWordRange: IntRange?,
    onSeekToWord: (Int, IntRange) -> Unit,
    onMeasureWordY: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var contextMenuLink by remember { mutableStateOf<String?>(null) }
    var contextMenuOffset by remember { mutableStateOf(DpOffset.Zero) }

    // The gesture detector is installed once per paragraph and reads the current string, layout and
    // callback through state, so it does not restart every time the highlighted word changes.
    val currentAnnotatedString by rememberUpdatedState(annotatedString)
    val currentLayoutResult by rememberUpdatedState(layoutResult)
    val currentOnSeekToWord by rememberUpdatedState(onSeekToWord)

    Box(modifier = modifier) {
        Text(
            text = annotatedString,
            style = baseStyle,
            onTextLayout = { lr -> layoutResult = lr },
            modifier = Modifier
                .wordHighlight(
                    isCurrentParagraph = isCurrentParagraph,
                    currentWordRange = activeWordRange,
                    layoutResult = layoutResult,
                    highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                    fontSizePx = with(LocalDensity.current) { baseStyle.fontSize.toPx() },
                )
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { pos ->
                            val layout = currentLayoutResult
                            if (layout != null) {
                                val offset = layout.getOffsetForPosition(pos)
                                val wordRange = currentAnnotatedString.text.wordRangeAt(offset)
                                if (wordRange != null) {
                                    currentOnSeekToWord(paragraphIndex, wordRange)
                                }
                            }
                        },
                        onLongPress = { pos ->
                            currentLayoutResult?.getOffsetForPosition(pos)?.let { offset ->
                                currentAnnotatedString.getStringAnnotations("link", offset, offset).firstOrNull()?.let { annotation ->
                                    contextMenuLink = annotation.item
                                    contextMenuOffset = DpOffset(pos.x.toDp(), pos.y.toDp())
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                        },
                    )
                },
        )

        DropdownMenu(expanded = contextMenuLink != null, onDismissRequest = { contextMenuLink = null }, offset = contextMenuOffset) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.reader_open_link)) },
                onClick = {
                    contextMenuLink?.let { uriHandler.openUri(it) }
                    contextMenuLink = null
                },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
            )
        }
    }

    // The highlight is drawn on top of the existing layout, so a new word does not re-run layout and
    // would never reach onTextLayout. Measure the current word's position here, whenever the word or
    // the layout changes, so the reader can keep centring it while it is spoken.
    LaunchedEffect(layoutResult, activeWordRange, isCurrentParagraph) {
        val layout = layoutResult ?: return@LaunchedEffect
        val wordRange = activeWordRange
        if (!isCurrentParagraph || wordRange == null) return@LaunchedEffect
        // The layout can still describe the previous text for a frame after an article change.
        if (layout.layoutInput.text.length != annotatedString.length) return@LaunchedEffect
        if (wordRange.first in 0 until layout.layoutInput.text.length) {
            onMeasureWordY(layout.getBoundingBox(wordRange.first).center.y)
        }
    }
}

/**
 * The whole word that contains [offset], or null when the offset is not inside one.
 *
 * Uses [isHighlightSeparatorAt], the same notion of a separator the highlighter and the seek
 * snapping use, so a tap selects exactly the word the highlight draws. Taps that land on a
 * separator or past the text seek nothing, matching the previous per-word annotation lookup.
 */
private fun String.wordRangeAt(offset: Int): IntRange? {
    if (offset !in indices) return null
    if (isHighlightSeparatorAt(offset)) return null
    var start = offset
    while (start > 0 && !isHighlightSeparatorAt(start - 1)) start--
    var end = offset + 1
    while (end < length && !isHighlightSeparatorAt(end)) end++
    return start until end
}

@Composable
private fun Modifier.wordHighlight(
    isCurrentParagraph: Boolean,
    currentWordRange: IntRange?,
    layoutResult: TextLayoutResult?,
    highlightColor: Color,
    fontSizePx: Float,
): Modifier {
    if (!isCurrentParagraph || currentWordRange == null || layoutResult == null) return this

    val density = LocalDensity.current
    val paddingPx = with(density) { 2.dp.toPx() }

    val wordInfo = remember(currentWordRange, layoutResult, fontSizePx, paddingPx) {
        val start = currentWordRange.first
        val end = currentWordRange.last + 1
        if (start < 0 || end > layoutResult.layoutInput.text.length) return@remember null

        // Trim punctuation from highlight for a cleaner look
        var trimmedEnd = end
        val text = layoutResult.layoutInput.text
        while (trimmedEnd > start && text[trimmedEnd - 1].isPunctuationOrWhitespace()) {
            trimmedEnd--
        }

        if (trimmedEnd <= start) return@remember null

        val startRect = layoutResult.getBoundingBox(start)
        val endRect = layoutResult.getBoundingBox(trimmedEnd - 1)

        // If the word wraps across lines, we only highlight the first part
        val line = layoutResult.getLineForOffset(start)
        val isSameLine = line == layoutResult.getLineForOffset(trimmedEnd - 1)

        // Use the baseline as the stable reference point for vertical alignment
        val baseline = layoutResult.getLineBaseline(line)

        val rectHeight = (fontSizePx * 1.2f) + (paddingPx * 2)
        // Center the highlight vertically relative to the baseline.
        // A visual center for a line of text is typically about 0.3em above the baseline.
        val highlightCenterY = baseline - (fontSizePx * 0.3f)
        val highlightTop = highlightCenterY - (rectHeight / 2)

        val offset = Offset(startRect.left - paddingPx, highlightTop)
        // If the range wraps onto the next line, highlight it up to the end of its first line
        // instead of drawing a box only as wide as the first character.
        val width = if (isSameLine) {
            endRect.right - startRect.left
        } else {
            val firstLineEnd = layoutResult.getLineEnd(line)
            if (firstLineEnd > start) {
                layoutResult.getBoundingBox(firstLineEnd - 1).right - startRect.left
            } else {
                startRect.width
            }
        }
        val size = Size(width + (paddingPx * 2), rectHeight)

        Pair(offset, size)
    } ?: return this

    return this.drawBehind {
        drawRoundRect(
            color = highlightColor,
            topLeft = wordInfo.first,
            size = wordInfo.second,
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
    }
}

private fun Char.isPunctuationOrWhitespace(): Boolean = isWhitespace() || !isLetterOrDigit()
