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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing

/**
 * A full-bleed row for content that outgrows [NarraListItem]: a title plus a stack of supporting
 * lines (or a progress bar) and optional trailing controls, such as a voice in `VoiceDataBox` or a
 * saved pronunciation.
 *
 * Material 3's `ListItem` derives its vertical rhythm from the line count it reads off the content
 * slots and top-aligns anything it classifies as three-line. A shorter text block then hugs the top
 * of the row with all of the leftover height below it. This row instead centres the text column in a
 * [NarraContentRowMinHeight] minimum, so the space above and below the text stays equal no matter
 * how many optional lines or controls appear. Add metadata to [content]; do not reach for `ListItem`.
 *
 * Row-level interaction modifiers (`clickable`, `selectable`) belong in [modifier]. They are applied
 * over the container background so the ripple stays visible.
 */
@Composable
fun NarraContentRow(
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Transparent,
    trailingContent: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = LocalNarraSpacing.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(containerColor)
            .then(modifier)
            .heightIn(min = NarraContentRowMinHeight)
            .padding(
                horizontal = spacing.screenHorizontal,
                vertical = spacing.rowVertical,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(spacing.itemVertical),
            content = content,
        )
        trailingContent?.invoke()
    }
}

/**
 * Minimum height of a content row. Two lines of text plus `rowVertical` on each side come to 64 dp,
 * so 72 dp leaves the text block optically centred inside the row instead of against one edge.
 */
private val NarraContentRowMinHeight = 72.dp
