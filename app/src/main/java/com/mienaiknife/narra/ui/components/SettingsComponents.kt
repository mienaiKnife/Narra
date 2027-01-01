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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing
import kotlin.math.roundToInt

/**
 * The single switch styling for the app. Keeping the colors here means a toggle looks the same in
 * a settings screen, a bottom sheet, or anywhere else it is reused.
 */
@Composable
fun NarraSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.primary,
            checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    )
}

@Composable
fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val spacing = LocalNarraSpacing.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = spacing.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = spacing.inlineGap),
            verticalArrangement = Arrangement.spacedBy(LocalNarraSpacing.current.itemVertical),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        NarraSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

@Composable
fun SettingsActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    titleColor: Color? = null,
    enabled: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val spacing = LocalNarraSpacing.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = spacing.rowVertical),
        verticalArrangement = Arrangement.spacedBy(LocalNarraSpacing.current.itemVertical),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = titleColor ?: Color.Unspecified,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content?.invoke(this)
    }
}

/**
 * The heading that starts a settings group. The first group on a screen passes [first] so it does
 * not add the section gap that separates it from the content above.
 */
@Composable
fun SettingsSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    first: Boolean = false,
) {
    val spacing = LocalNarraSpacing.current
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(
            top = if (first) 0.dp else spacing.sectionGap,
            bottom = spacing.sectionLabelBottom,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSliderRow(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    steps: Int = 0,
    enabled: Boolean = true,
) {
    val sliderColors = SliderDefaults.colors(
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.primaryContainer,
        activeTickColor = MaterialTheme.colorScheme.onPrimary,
        inactiveTickColor = MaterialTheme.colorScheme.primary,
    )
    val spacing = LocalNarraSpacing.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.rowVertical),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacing.itemVertical)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Material3 1.5 removed the value+track overload; drive a state instead. Keep the
        // external value authoritative so a settings reload is reflected immediately.
        val sliderState = remember(steps, valueRange) {
            SliderState(value = value, steps = steps, trackRange = valueRange)
        }
        sliderState.value = value
        Slider(
            state = sliderState,
            onValueChange = onValueChange,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.inlineGap),
            colors = sliderColors,
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    colors = sliderColors,
                )
            },
        )
    }
}

/**
 * One choice of a single-select dropdown: a radio button plus its label. Every dropdown menu in the
 * app uses it — [SettingDropDownItem] rows and the compact filters that sit on a section heading —
 * so options are marked the same way no matter which trigger opened the menu.
 */
@Composable
fun NarraDropdownMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val spacing = LocalNarraSpacing.current
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = selected,
                    onClick = null,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(start = spacing.layoutGap),
                )
            }
        },
        onClick = onClick,
    )
}

/**
 * Minimum share of the row reserved for the current value when the title itself is long. Without
 * it a title wider than the row would leave the value with no room to wrap into.
 */
private const val MIN_VALUE_WIDTH_FRACTION = 1f / 3f

/**
 * A settings row that shows the current value in [MaterialTheme.colorScheme.primary] and opens a
 * radio menu with the alternatives.
 */
@Composable
fun <T> SettingDropDownItem(
    title: String,
    subtitle: String?,
    selectedValue: T,
    options: List<T>,
    onValueChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionLabel: @Composable (T) -> String = { it.toString() },
) {
    var expanded by remember { mutableStateOf(false) }
    val spacing = LocalNarraSpacing.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val bodyLargeStyle = MaterialTheme.typography.bodyLarge
    val valueText = optionLabel(selectedValue)
    val titleNaturalWidth = remember(title, bodyLargeStyle, textMeasurer, density) {
        textMeasurer.measure(AnnotatedString(title), bodyLargeStyle).size.width
    }
    val valueNaturalWidth = remember(valueText, bodyLargeStyle, textMeasurer, density) {
        textMeasurer.measure(AnnotatedString(valueText), bodyLargeStyle).size.width
    }
    val inlineGapPx = with(density) { spacing.inlineGap.roundToPx() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button) { expanded = true }
            .padding(vertical = spacing.rowVertical),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // Cap the value to the space left beside the title so a long value wraps rather than
            // squeezing the title, while values that fit keep their natural width.
            val valueMaxWidthPx = if (constraints.maxWidth == Constraints.Infinity) {
                constraints.maxWidth
            } else {
                (constraints.maxWidth - titleNaturalWidth - inlineGapPx)
                    .coerceAtLeast((constraints.maxWidth * MIN_VALUE_WIDTH_FRACTION).roundToInt())
                    .coerceAtMost(constraints.maxWidth)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = spacing.inlineGap),
                    verticalArrangement = Arrangement.spacedBy(
                        LocalNarraSpacing.current.itemVertical,
                    ),
                ) {
                    Text(
                        text = title,
                        style = bodyLargeStyle,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = valueText,
                    style = bodyLargeStyle,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = if (valueNaturalWidth > valueMaxWidthPx) {
                        TextAlign.End
                    } else {
                        TextAlign.Start
                    },
                    modifier = Modifier.layout { measurable, constraints ->
                        val maxValueWidth = valueMaxWidthPx.coerceAtMost(constraints.maxWidth)
                        val placeable = measurable.measure(
                            constraints.copy(maxWidth = maxValueWidth),
                        )
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
                )
            }
        }

        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                NarraDropdownMenuItem(
                    label = optionLabel(option),
                    selected = option == selectedValue,
                    onClick = {
                        onValueChange(option)
                        expanded = false
                    },
                )
            }
        }
    }
}
