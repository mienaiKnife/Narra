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
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LazyListScrollMetricsTest {
    @Test
    fun `uniform rows track the scroll offset exactly`() {
        val cache = LazyListScrollMetrics()

        val atTop = cache.measure(
            layout(
                totalItems = 100,
                viewport = 1_000,
                visible = listOf(item(index = 0, offset = 0, size = 100)),
            ),
        )

        val scrolled = cache.measure(
            layout(
                totalItems = 100,
                viewport = 1_000,
                visible = listOf(item(index = 3, offset = -50, size = 100)),
            ),
        )

        assertEquals(0f, atTop!!.scrollOffset)
        assertEquals(10_000f, atTop.contentSize)
        // Three rows above the viewport plus the half row that is scrolled past.
        assertEquals(350f, scrolled!!.scrollOffset)
        assertEquals(10_000f, scrolled.contentSize)
    }

    @Test
    fun `mixed heights do not jump when an item leaves the viewport`() {
        val cache = LazyListScrollMetrics()
        val heights = listOf(500, 50, 300, 30, 400)

        // First block on its own, then the two of them sharing the viewport.
        cache.measure(
            layout(totalItems = heights.size, viewport = 300, visible = listOf(item(0, 0, 500))),
        )
        cache.measure(
            layout(
                totalItems = heights.size,
                viewport = 300,
                visible = listOf(item(0, -300, 500), item(1, 200, 50)),
            ),
        )

        val lastPixelOfFirst = cache.measure(
            layout(
                totalItems = heights.size,
                viewport = 300,
                visible = listOf(item(0, -499, 500), item(1, 1, 50)),
            ),
        )!!
        val secondBlock = cache.measure(
            layout(
                totalItems = heights.size,
                viewport = 300,
                visible = listOf(item(1, 0, 50)),
            ),
        )!!

        assertEquals(499f, lastPixelOfFirst.scrollOffset)
        // One more pixel of scrolling moves the thumb by exactly one pixel.
        assertEquals(500f, secondBlock.scrollOffset)
        assertEquals(1f, secondBlock.scrollOffset - lastPixelOfFirst.scrollOffset)
    }

    @Test
    fun `measured heights are kept once an item scrolls away`() {
        val cache = LazyListScrollMetrics()

        cache.measure(
            layout(
                totalItems = 6,
                viewport = 300,
                visible = listOf(item(0, 0, 100), item(1, 100, 200), item(2, 300, 500)),
            ),
        )
        val scrolled = cache.measure(
            layout(
                totalItems = 6,
                viewport = 300,
                visible = listOf(item(3, 0, 700)),
            ),
        )!!

        // 100 + 200 + 500 were measured while they were on screen.
        assertEquals(800f, scrolled.scrollOffset)
    }

    @Test
    fun `a different item at the same index drops the stale height`() {
        val cache = LazyListScrollMetrics()

        cache.measure(layout(totalItems = 2, viewport = 100, visible = listOf(item(0, 0, 1_000))))
        val replaced = cache.measure(
            layout(
                totalItems = 2,
                viewport = 100,
                visible = listOf(item(0, 0, 100, key = "replaced")),
            ),
        )!!

        // Second item is unmeasured, so it falls back to the only measured height.
        assertEquals(200f, replaced.contentSize)
    }

    @Test
    fun `size hints scale the estimate for items that were never laid out`() {
        val cache = LazyListScrollMetrics(sizeHints = listOf(1f, 2f, 3f, 4f))

        val metrics = cache.measure(
            layout(
                totalItems = 4,
                viewport = 100,
                visible = listOf(item(0, 0, 100)),
            ),
        )!!

        // The measured block is one hint unit tall, so 100 + 200 + 300 + 400.
        assertEquals(1_000f, metrics.contentSize)
    }

    @Test
    fun `content padding is part of the scroll range`() {
        val cache = LazyListScrollMetrics()

        val atTop = cache.measure(
            layout(
                totalItems = 3,
                viewport = 200,
                visible = listOf(item(0, 0, 100)),
                beforePadding = 100,
                afterPadding = 50,
            ),
        )!!
        val atBottom = cache.measure(
            layout(
                totalItems = 3,
                viewport = 200,
                visible = listOf(item(2, -50, 100)),
                beforePadding = 100,
                afterPadding = 50,
            ),
        )!!

        assertEquals(0f, atTop.scrollOffset)
        assertEquals(450f, atTop.contentSize)
        assertEquals(250f, atTop.scrollRange)
        assertEquals(250f, atBottom.scrollOffset)
        assertEquals(1f, atBottom.positionFraction)
    }

    @Test
    fun `an empty list has nothing to draw`() {
        val cache = LazyListScrollMetrics()

        assertNull(cache.measure(layout(totalItems = 0, viewport = 500, visible = emptyList())))
        assertNotNull(
            cache.measure(layout(totalItems = 1, viewport = 500, visible = listOf(item(0, 0, 10)))),
        )
    }
}

private fun item(
    index: Int,
    offset: Int,
    size: Int,
    key: Any = index,
): LazyListItemInfo = object : LazyListItemInfo {
    override val index: Int = index
    override val key: Any = key
    override val offset: Int = offset
    override val size: Int = size
}

private fun layout(
    totalItems: Int,
    viewport: Int,
    visible: List<LazyListItemInfo>,
    beforePadding: Int = 0,
    afterPadding: Int = 0,
    spacing: Int = 0,
): LazyListLayoutInfo = object : LazyListLayoutInfo {
    override val visibleItemsInfo: List<LazyListItemInfo> = visible
    override val viewportStartOffset: Int = -beforePadding
    override val viewportEndOffset: Int = viewport - beforePadding
    override val totalItemsCount: Int = totalItems
    override val viewportSize: IntSize = IntSize(1_000, viewport)
    override val orientation: Orientation = Orientation.Vertical
    override val reverseLayout: Boolean = false
    override val beforeContentPadding: Int = beforePadding
    override val afterContentPadding: Int = afterPadding
    override val mainAxisItemSpacing: Int = spacing
}
