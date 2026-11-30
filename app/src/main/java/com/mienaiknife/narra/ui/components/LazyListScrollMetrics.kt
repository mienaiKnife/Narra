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

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.lazy.LazyListLayoutInfo

/** Shortest the scrollbar thumb can get, as a fraction of the track height. */
internal const val MinThumbFraction = 0.1f

/** Scroll geometry of a lazy list, in pixels, used to place and scrub the scrollbar thumb. */
internal data class ScrollMetrics(
    val scrollOffset: Float,
    val contentSize: Float,
    val viewportSize: Float,
) {
    /** Total distance the list can scroll, in pixels. */
    val scrollRange: Float
        get() = (contentSize - viewportSize).coerceAtLeast(0f)

    /** How much of the list is scrolled past, as a fraction of [scrollRange]. */
    val positionFraction: Float
        get() {
            val range = scrollRange
            return if (range <= 0f) 0f else (scrollOffset / range).coerceIn(0f, 1f)
        }

    /** Height of the thumb as a fraction of the track. */
    val thumbFraction: Float
        get() =
            if (contentSize <= 0f) {
                1f
            } else {
                (viewportSize / contentSize).coerceIn(MinThumbFraction, 1f)
            }
}

/**
 * Builds [ScrollMetrics] for a lazy list from the heights of the items it has actually laid out.
 *
 * [androidx.compose.foundation.ScrollableState.scrollIndicatorState] estimates both the content
 * size and the scroll offset from the average size of the items *currently on screen*. When those
 * items differ in height - the reader mixes headings, paragraphs, rules, tables, quotes and images
 * - that average changes whenever a different kind of block enters or leaves the viewport, and the
 * estimate retroactively rescales every item above it. The thumb then lurches even though the list
 * itself scrolled evenly.
 *
 * This cache remembers the measured height of every item once it has been laid out, so the items
 * above the viewport keep a fixed height and [ScrollMetrics.scrollOffset] advances exactly with the
 * scroll gesture. Items that have never been laid out are estimated from [sizeHints], calibrated
 * against the heights that have been measured.
 *
 * @param sizeHints relative height of each item, in list order, used only for items that have not
 * been laid out yet. Pass null for lists with uniformly sized rows; the average measured height is
 * used instead. Recreate the list whenever the underlying items change so the cache starts over.
 */
internal class LazyListScrollMetrics(private val sizeHints: List<Float>? = null) {
    private val measuredHeights = HashMap<Int, Int>()
    private val measuredKeys = HashMap<Int, Any>()

    /** Returns the current geometry, or null when there is nothing to draw a thumb for. */
    fun measure(layoutInfo: LazyListLayoutInfo): ScrollMetrics? {
        val itemCount = layoutInfo.totalItemsCount
        val viewportSize =
            if (layoutInfo.orientation == Orientation.Vertical) {
                layoutInfo.viewportSize.height
            } else {
                layoutInfo.viewportSize.width
            }
        val firstVisible = layoutInfo.visibleItemsInfo.firstOrNull() ?: return null
        if (itemCount <= 0 || viewportSize <= 0) return null

        layoutInfo.visibleItemsInfo.forEach { item ->
            if (measuredKeys[item.index] != item.key) {
                measuredKeys[item.index] = item.key
                measuredHeights.remove(item.index)
            }
            measuredHeights[item.index] = item.size
        }
        if (measuredHeights.size > itemCount) {
            measuredHeights.keys.removeAll { it >= itemCount }
            measuredKeys.keys.removeAll { it >= itemCount }
        }

        // Calibrate the hints against the measured items so the estimate follows the reader's font
        // size, line spacing and the actual amount of trailing spacing.
        var measuredHeight = 0.0
        var measuredHint = 0.0
        var measuredCount = 0
        measuredHeights.forEach { (index, height) ->
            if (index < itemCount) {
                measuredHeight += height
                measuredHint += hintAt(index)
                measuredCount++
            }
        }
        val heightPerHint = if (measuredHint > 0.0) measuredHeight / measuredHint else 0.0
        val averageHeight = if (measuredCount > 0) measuredHeight / measuredCount else 0.0

        fun heightAt(index: Int): Double = measuredHeights[index]?.toDouble()
            ?: if (heightPerHint > 0.0) hintAt(index) * heightPerHint else averageHeight

        val spacing = layoutInfo.mainAxisItemSpacing
        var aboveViewport = 0.0
        for (index in 0 until firstVisible.index) {
            aboveViewport += heightAt(index) + spacing
        }

        var content = 0.0
        for (index in 0 until itemCount) {
            content += heightAt(index)
        }
        content += spacing.toDouble() * (itemCount - 1)
        content += layoutInfo.beforeContentPadding + layoutInfo.afterContentPadding

        return ScrollMetrics(
            scrollOffset = (aboveViewport - firstVisible.offset).toFloat(),
            contentSize = content.toFloat(),
            viewportSize = viewportSize.toFloat(),
        )
    }

    private fun hintAt(index: Int): Double {
        val hint = sizeHints?.getOrNull(index) ?: return 1.0
        return if (hint.isFinite() && hint > 0f) hint.toDouble() else 1.0
    }
}
