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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.mienaiknife.narra.R
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing
import com.mienaiknife.narra.ui.theme.NarraTheme

/**
 * The app's standard two-line list row with an optional leading icon. Settings, About, and Licenses
 * all use it so their rows share the same typography, leading icon size, and padding.
 *
 * Material 3's `ListItem` treats a wrapped supporting line as a three-line row and top-aligns its
 * leading and trailing content, which leaves the icon off-centre with OpenDyslexic3. This row lays
 * out the same slots itself and centres them vertically at every line count. The 16 dp screen inset
 * and 16 dp icon-to-text gap are equal; do not add extra padding to the icon.
 *
 * For rows with richer content (progress, multiple supporting lines, inline buttons) use a
 * `ListItem` with [narraListItemColors] and the same text styles.
 */
@Composable
fun NarraListItem(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingIcon: ImageVector? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    containerColor: Color = Color.Transparent,
) {
    val spacing = LocalNarraSpacing.current
    val hasSupporting = subtitle != null || supportingContent != null

    Surface(
        modifier = Modifier
            .semantics(mergeDescendants = true) {}
            .then(modifier)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(
                    min = if (hasSupporting) {
                        NarraListItemTwoLineMinHeight
                    } else {
                        NarraListItemOneLineMinHeight
                    },
                )
                .padding(
                    horizontal = spacing.screenHorizontal,
                    vertical = spacing.rowVertical,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingContent != null || leadingIcon != null) {
                Box(modifier = Modifier.padding(end = spacing.layoutGap)) {
                    if (leadingContent != null) {
                        leadingContent()
                    } else if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                )
                when {
                    supportingContent != null -> supportingContent()
                    subtitle != null -> Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (trailingContent != null) {
                Box(modifier = Modifier.padding(start = spacing.layoutGap)) {
                    trailingContent()
                }
            }
        }
    }
}

private val NarraListItemOneLineMinHeight = 56.dp
private val NarraListItemTwoLineMinHeight = 72.dp

@Composable
fun narraListItemColors(containerColor: Color = Color.Transparent) = ListItemDefaults.colors(
    containerColor = containerColor,
)

@Preview(
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    backgroundColor = 0xFF191919,
)
@Composable
private fun NarraListItemPreview() {
    NarraTheme(darkTheme = true, dynamicColor = false) {
        Surface {
            NarraListItem(
                title = stringResource(R.string.settings_ui_title),
                subtitle = stringResource(R.string.settings_ui_subtitle),
                leadingIcon = Icons.Default.Settings,
                onClick = {},
            )
        }
    }
}
