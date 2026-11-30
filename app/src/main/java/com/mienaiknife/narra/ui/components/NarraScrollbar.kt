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
package com.mienaiknife.narra.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mienaiknife.narra.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Opacity of the thumb at full visibility. */
private const val ThumbOpacity = 0.3f

private const val FadeDurationMillis = 300

/** How long the scrollbar stays visible after scrolling or dragging stops. */
private const val FadeOutDelayMillis = 1_500L

private val TrackWidth = 16.dp
private val ThumbWidth = 4.dp
private val ThumbEndPadding = 6.dp

/**
 * Overlay scrollbar for [lazyListState]: a sliding thumb plus a wider strip that scrubs the list.
 *
 * The thumb geometry is read from [LazyListScrollMetrics] inside the draw phase, so scrolling
 * invalidates drawing only - it never recomposes or remeasures the scrollbar, and the thumb tracks
 * the list 1:1 instead of easing behind it. The metrics are built from the heights of the items the
 * list has already laid out rather than from the visible-item average behind
 * `ScrollableState.scrollIndicatorState`, which jumps when item heights differ.
 *
 * @param itemSizeHints relative height of each item, in list order, used to estimate items that
 * have not been laid out yet. Only needed by lists with strongly varying item heights, like the
 * reader; remember it on the content it describes so the height cache resets with the content.
 * @param topPadding distance between the top of the track and the top of the parent.
 * @param bottomPadding distance between the bottom of the track and the bottom of the parent. The
 * reader insets the track by the height of its top bar and playback controls.
 */
@Composable
fun BoxScope.NarraScrollbar(
    lazyListState: LazyListState,
    modifier: Modifier = Modifier,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    onInteraction: () -> Unit = {},
    itemSizeHints: List<Float>? = null,
) {
    var isDragging by remember { mutableStateOf(false) }
    var visibleRecently by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val metricsCache = remember(lazyListState, itemSizeHints) {
        LazyListScrollMetrics(itemSizeHints)
    }

    val isScrollInProgress = lazyListState.isScrollInProgress
    LaunchedEffect(isScrollInProgress, isDragging) {
        if (isScrollInProgress || isDragging) {
            visibleRecently = true
        } else {
            delay(FadeOutDelayMillis)
            visibleRecently = false
        }
    }

    val alpha = animateFloatAsState(
        targetValue = if (visibleRecently) 1f else 0f,
        animationSpec = tween(durationMillis = FadeDurationMillis),
        label = "scrollbarAlpha",
    )
    val currentOnInteraction = rememberUpdatedState(onInteraction)

    ScrollbarContainer(
        lazyListState = lazyListState,
        metricsCache = metricsCache,
        thumbColor = MaterialTheme.colorScheme.onSurface,
        alpha = alpha,
        modifier = modifier
            .padding(top = topPadding, bottom = bottomPadding)
            .pointerInput(lazyListState, metricsCache) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val trackHeight = size.height.toFloat()
                    val current = lazyListState.scrollMetrics(metricsCache)
                        ?: return@awaitEachGesture
                    if (trackHeight <= 0f || current.scrollRange <= 0f) {
                        return@awaitEachGesture
                    }

                    isDragging = true
                    currentOnInteraction.value()
                    // The thumb can only travel trackHeight minus its own length, so divide by
                    // that travel distance to keep the thumb under the finger.
                    val travel = (trackHeight * (1f - current.thumbFraction)).coerceAtLeast(1f)
                    try {
                        // Drop any running fling instead of letting it fight the scrub.
                        coroutineScope.launch { lazyListState.scroll {} }

                        lazyListState.scrubTo(metricsCache, down.position.y / travel)
                        var lastY = down.position.y
                        drag(down.id) { change ->
                            change.consume()
                            lazyListState.scrubBy(metricsCache, (change.position.y - lastY) / travel)
                            lastY = change.position.y
                        }
                    } finally {
                        isDragging = false
                    }
                }
            },
    )
}

/**
 * Current scroll geometry of the list, or null when there is nothing to measure.
 *
 * Reversed lists are not used by Narra, so they keep the previous, average-based behaviour instead
 * of reimplementing the height cache against a bottom-up coordinate system.
 */
private fun LazyListState.scrollMetrics(cache: LazyListScrollMetrics): ScrollMetrics? {
    val info = layoutInfo
    if (!info.reverseLayout) return cache.measure(info)

    val indicator = scrollIndicatorState ?: return null
    return ScrollMetrics(
        scrollOffset = indicator.scrollOffset.toFloat(),
        contentSize = indicator.contentSize.toFloat(),
        viewportSize = indicator.viewportSize.toFloat(),
    )
}

/**
 * Jumps the list so that [fraction] of the thumb's travel is above the viewport.
 *
 * The drag applies raw deltas on purpose: every pointer event must land immediately, while the
 * suspend scrolling APIs cancel each other when called once per event, which is what made the
 * thumb lag behind the finger.
 */
private fun LazyListState.scrubTo(metricsCache: LazyListScrollMetrics, fraction: Float) {
    val metrics = scrollMetrics(metricsCache) ?: return
    val target = metrics.scrollRange * fraction.coerceIn(0f, 1f)
    dispatchRawDelta(target - metrics.scrollOffset)
}

/** Scrolls by [fractionDelta] of the scrollable range, relative to the current position. */
private fun LazyListState.scrubBy(metricsCache: LazyListScrollMetrics, fractionDelta: Float) {
    val metrics = scrollMetrics(metricsCache) ?: return
    dispatchRawDelta(fractionDelta * metrics.scrollRange)
}

@Composable
private fun BoxScope.ScrollbarContainer(
    lazyListState: LazyListState,
    metricsCache: LazyListScrollMetrics,
    thumbColor: Color,
    alpha: State<Float>,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.scrollbar_desc)
    Box(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(TrackWidth)
            .semantics {
                contentDescription = description
            },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = ThumbEndPadding)
                .width(ThumbWidth)
                .fillMaxHeight()
                .drawBehind {
                    val currentAlpha = alpha.value
                    if (currentAlpha <= 0f) return@drawBehind

                    val current = metricsCache.measure(lazyListState.layoutInfo)
                        ?: return@drawBehind
                    if (current.scrollRange <= 0f) return@drawBehind

                    val thumbHeight = size.height * current.thumbFraction
                    drawRoundRect(
                        color = thumbColor.copy(alpha = ThumbOpacity * currentAlpha),
                        topLeft = Offset(0f, (size.height - thumbHeight) * current.positionFraction),
                        size = Size(size.width, thumbHeight),
                        cornerRadius = CornerRadius(size.width / 2f),
                    )
                },
        )
    }
}
