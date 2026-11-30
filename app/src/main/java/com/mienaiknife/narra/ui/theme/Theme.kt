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
package com.mienaiknife.narra.ui.theme

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * The app's spacing scale. Values sit on the 4 dp grid and are named for the context they belong
 * to, not for their size, so a screen asks for "the gap between list rows" instead of writing
 * `16.dp` itself. All of these are layout spacing; fixed sizes (icons, thumbnails, breakpoints)
 * stay as literal `dp` constants next to the component that owns them.
 *
 * See docs/DESIGN.md#spacing for which token belongs to which context.
 */
data class NarraSpacing(
    /** Title-to-subtitle gap. Drops to 0 dp for the taller OpenDyslexic3 glyphs. */
    val itemVertical: Dp = 4.dp,
    /** Compact gap: icon-to-label, inline metadata, a control and its caption. */
    val inlineGap: Dp = 8.dp,
    /** Gap between a 64 dp media thumbnail and its text block. */
    val mediaGap: Dp = 12.dp,
    /** Horizontal page gutter; also the inset owned by full-bleed list rows. */
    val screenHorizontal: Dp = 16.dp,
    /** Gap above and below a screen header, and between stacked list rows. */
    val layoutGap: Dp = 16.dp,
    /** Vertical padding of a settings row. */
    val rowVertical: Dp = 8.dp,
    /** Gap between major sections and between settings groups. */
    val sectionGap: Dp = 24.dp,
    /** Gap between a section heading and its first row. */
    val sectionLabelBottom: Dp = 8.dp,
    /** Internal padding of a compact card or grouped container. */
    val cardPadding: Dp = 12.dp,
    /** Gap between sibling cards. */
    val cardGap: Dp = 12.dp,
    /** Horizontal gutter and bottom padding of a bottom sheet's custom content. */
    val sheetPadding: Dp = 24.dp,
    /** Horizontal gutter of the reader's prose. */
    val readerHorizontal: Dp = 24.dp,
    /** Gap between stacked form fields in a dialog. */
    val fieldGap: Dp = 12.dp,
    /** Bottom clearance at the end of a scrollable screen or list. */
    val listBottom: Dp = 32.dp,
    /** Outer padding of a centered empty or error state. */
    val statePadding: Dp = 32.dp,
    /** Maximum height of the voice list inside the Voices screen. */
    val voiceListMaxHeight: Dp = 260.dp,
)

val LocalNarraSpacing = staticCompositionLocalOf { NarraSpacing() }

@Composable
fun NarraTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    fontFamily: FontFamily = FontFamily.Default,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    val view = LocalView.current
    val activity = view.context as? ComponentActivity
    if (!view.isInEditMode && activity != null) {
        // Only reinstall the edge-to-edge/system bar configuration when the host activity or the
        // resolved color scheme actually changes, not on every recomposition.
        LaunchedEffect(activity, darkTheme, colorScheme) {
            activity.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                ) { darkTheme },
                navigationBarStyle = SystemBarStyle.auto(
                    colorScheme.surfaceContainer.toArgb(),
                    colorScheme.surfaceContainer.toArgb(),
                ) { darkTheme },
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.window.isNavigationBarContrastEnforced = false
            }

            val insetsController = WindowCompat.getInsetsController(activity.window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    val spacing = when (fontFamily) {
        OpenDyslexic3 -> NarraSpacing(itemVertical = 0.dp)
        else -> NarraSpacing(itemVertical = 4.dp)
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = getTypography(fontFamily),
    ) {
        CompositionLocalProvider(
            LocalNarraSpacing provides spacing,
            content = content,
        )
    }
}
