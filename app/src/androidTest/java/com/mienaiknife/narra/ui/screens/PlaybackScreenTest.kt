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
package com.mienaiknife.narra.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontFamily
import com.mienaiknife.narra.data.models.SampleArticles
import com.mienaiknife.narra.domain.models.ContentBlock
import com.mienaiknife.narra.domain.models.RichText
import com.mienaiknife.narra.ui.viewmodels.ReaderUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PlaybackScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun playbackScreen_displaysArticleDetails() {
        val article = SampleArticles.all.first()

        composeTestRule.setContent {
            ReaderContent(
                uiState =
                ReaderUiState(
                    article = article,
                    isPlaying = false,
                    currentPosition = 0L,
                    duration = 100000L,
                ),
                readerFontFamily = FontFamily.Default,
                readerFontSize = 18f,
                lineSpacing = 1.5f,
                tapToShowControls = true,
                autoFullscreen = false,
                onBack = {},
                onTogglePlayPause = {},
                onSeekToWord = { _, _ -> },
                onSkipForward = {},
                onSkipBackward = {},
                onSkipNext = {},
                onCycleSpeed = {},
                onToggleFavorite = {},
                onSetSleepTimer = {},
                onSetSearchQuery = {},
            )
        }

        composeTestRule.onNodeWithText(article.title).assertIsDisplayed()
        // The source is displayed along with the date in ReaderTopBar, so we search for a node containing the source text
        composeTestRule.onNodeWithText(article.source, substring = true).assertIsDisplayed()
    }

    @Test
    fun playbackScreen_callsTogglePlayPause_whenClicked() {
        var toggleClicked = false

        composeTestRule.setContent {
            ReaderContent(
                uiState =
                ReaderUiState(
                    article = SampleArticles.all.first(),
                    isPlaying = false,
                ),
                readerFontFamily = FontFamily.Default,
                readerFontSize = 18f,
                lineSpacing = 1.5f,
                tapToShowControls = true,
                autoFullscreen = false,
                onBack = {},
                onTogglePlayPause = { toggleClicked = true },
                onSeekToWord = { _, _ -> },
                onSkipForward = {},
                onSkipBackward = {},
                onSkipNext = {},
                onCycleSpeed = {},
                onToggleFavorite = {},
                onSetSleepTimer = {},
                onSetSearchQuery = {},
            )
        }

        // Search for play button by content description
        composeTestRule.onNodeWithContentDescription("Play").performClick()
        assert(toggleClicked)
    }

    @Test
    fun reader_tapWhileControlsHidden_onlyRevealsControls() {
        val article = SampleArticles.all.first()
        // A single space-free word per paragraph, so a tap on the paragraph's centre is always on
        // a word that would seek. Enough paragraphs keep the current one away from the top, which
        // is what lets the auto-fullscreen timer hide the controls.
        val blocks = List(60) { index -> ContentBlock.Paragraph(RichText("Paragraph${index + 1}")) }
        val currentParagraph = blocks[30].text.text
        var seekCount = 0

        composeTestRule.setContent {
            ReaderContent(
                uiState =
                ReaderUiState(
                    article = article,
                    blocks = blocks,
                    isPlaying = true,
                    currentPosition = 46_000L,
                    duration = 180_000L,
                    currentParagraphIndex = 30,
                ),
                readerFontFamily = FontFamily.Default,
                readerFontSize = 18f,
                lineSpacing = 1.5f,
                tapToShowControls = true,
                autoFullscreen = true,
                onBack = {},
                onTogglePlayPause = {},
                onSeekToWord = { _, _ -> seekCount++ },
                onSkipForward = {},
                onSkipBackward = {},
                onSkipNext = {},
                onCycleSpeed = {},
                onToggleFavorite = {},
                onSetSleepTimer = {},
                onSetSearchQuery = {},
            )
        }

        // Playing with auto-fullscreen hides the controls, and with them the top bar title, after
        // five seconds.
        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            composeTestRule.onAllNodesWithText(article.title).fetchSemanticsNodes().isEmpty()
        }

        composeTestRule.onNodeWithText(currentParagraph).performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText(article.title).fetchSemanticsNodes().isNotEmpty()
        }
        // The tap that reveals the controls must not also seek into the word under the finger.
        assertEquals(0, seekCount)

        // With the controls visible the same tap seeks again.
        composeTestRule.onNodeWithText(currentParagraph).performClick()
        assertEquals(1, seekCount)
    }
}
