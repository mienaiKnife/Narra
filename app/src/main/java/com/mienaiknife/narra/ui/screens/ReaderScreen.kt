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

import android.app.Activity
import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mienaiknife.narra.R
import com.mienaiknife.narra.data.models.SampleArticles
import com.mienaiknife.narra.data.parsing.HtmlParser
import com.mienaiknife.narra.ui.components.ErrorView
import com.mienaiknife.narra.ui.components.NarraScrollbar
import com.mienaiknife.narra.ui.components.NarraTextFieldShape
import com.mienaiknife.narra.ui.components.narraTextFieldColors
import com.mienaiknife.narra.ui.screens.reader.ReaderContentList
import com.mienaiknife.narra.ui.screens.reader.ReaderPlaybackControls
import com.mienaiknife.narra.ui.screens.reader.ReaderTopBar
import com.mienaiknife.narra.ui.screens.reader.estimatedHeightHint
import com.mienaiknife.narra.ui.theme.DEFAULT_LINE_SPACING
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing
import com.mienaiknife.narra.ui.theme.NarraTheme
import com.mienaiknife.narra.ui.theme.ThemeViewModel
import com.mienaiknife.narra.ui.theme.getFontFamily
import com.mienaiknife.narra.ui.viewmodels.ReaderUiState
import com.mienaiknife.narra.ui.viewmodels.ReaderViewModel
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val ReaderTopPadding = 105.dp
private val ReaderBottomPadding = 220.dp

@Composable
fun ReaderScreen(
    onBack: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
    themeViewModel: ThemeViewModel,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val themeUiState by themeViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.uiEvent.collect { event ->
            when (event) {
                is ReaderViewModel.UiEvent.ShowSnackbar -> {
                    snackbarHostState.showSnackbar(event.uiText.asString(context))
                }
            }
        }
    }

    // Automatically close the screen if the queue finishes (article becomes null)
    LaunchedEffect(uiState.article, uiState.isLoading) {
        if ((!uiState.isLoading) && (uiState.article == null)) {
            onBack()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (uiState.isLoading) {
            Box(modifier = Modifier.fillMaxSize()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
        } else if (uiState.error != null) {
            ErrorView(
                error = uiState.error!!,
                onRetry = viewModel::retry,
                onBack = onBack,
            )
        } else {
            uiState.article?.let {
                ReaderContent(
                    uiState = uiState,
                    readerFontFamily = getFontFamily(themeUiState.readerFontFamily),
                    readerFontSize = themeUiState.readerFontSize,
                    lineSpacing = themeUiState.lineSpacing.toFloatOrNull() ?: DEFAULT_LINE_SPACING,
                    tapToShowControls = themeUiState.tapToShowControls,
                    autoFullscreen = themeUiState.autoFullscreen,
                    onBack = onBack,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onSeekToWord = viewModel::seekToWord,
                    onSkipForward = viewModel::skipForward,
                    onSkipBackward = viewModel::skipBackward,
                    onSkipNext = viewModel::skipNext,
                    onCycleSpeed = viewModel::cycleSpeed,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onSetSleepTimer = viewModel::setSleepTimer,
                    onSetSearchQuery = viewModel::setSearchQuery,
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderContent(
    uiState: ReaderUiState,
    readerFontFamily: androidx.compose.ui.text.font.FontFamily,
    readerFontSize: Float,
    lineSpacing: Float,
    tapToShowControls: Boolean,
    autoFullscreen: Boolean,
    onBack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToWord: (Int, IntRange) -> Unit,
    onSkipForward: () -> Unit,
    onSkipBackward: () -> Unit,
    onSkipNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    onSetSearchQuery: (String) -> Unit,
) {
    val article = uiState.article ?: return
    val blocks = uiState.blocks
    val currentParagraphIndex = uiState.currentParagraphIndex

    var isControlsVisible by remember { mutableStateOf(value = true) }
    var lastInteractionTrigger by remember { mutableIntStateOf(0) }
    var isMenuExpanded by remember { mutableStateOf(false) }
    var isSleepTimerSheetVisible by remember { mutableStateOf(false) }
    var isSearchSheetVisible by remember { mutableStateOf(false) }

    // The scrollbar track runs between the reader's own bars. Their heights depend on the status
    // and navigation bar insets, the article title and the tablet layout, so measure them instead
    // of guessing. AnimatedVisibility stops reporting once a bar has faded out, which keeps the
    // track in place while the controls are hidden.
    var topBarHeight by remember { mutableStateOf(0.dp) }
    var playbackControlsHeight by remember { mutableStateOf(0.dp) }
    // The top bar is an overlay: the list paints underneath it, so the top content padding is what
    // keeps the first line out of the bar. The bar grows with the status bar inset and the reader
    // font scale, so remember the largest height it has measured, never less than the design value.
    // Keeping the largest also stops the prose from reflowing while the system bars hide with the
    // controls.
    var readerTopPadding by remember { mutableStateOf(ReaderTopPadding) }

    val context = LocalContext.current
    val view = LocalView.current
    val isPreview = LocalInspectionMode.current
    val windowInfo = LocalWindowInfo.current
    val density = LocalDensity.current
    val spacing = LocalNarraSpacing.current

    // Estimate the scroll offset needed to center the paragraph on the first frame.
    // This reduces flicker before the actual word measurement is available.
    val initialScrollOffset = remember(article.id) {
        val screenHeightPx = windowInfo.containerSize.height.toFloat()
        val targetViewportY = screenHeightPx * 0.5f
        val topPaddingPx = with(density) { readerTopPadding.toPx() }
        // The offset is measured inside the list, after its top content padding, so the current
        // paragraph's top sits at topPaddingPx - offset on screen.
        // topPaddingPx - offset = targetViewportY => offset = topPaddingPx - targetViewportY
        (topPaddingPx - targetViewportY).toInt()
    }

    val scrollState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentParagraphIndex,
        initialFirstVisibleItemScrollOffset = initialScrollOffset,
    )

    // The reader mixes headings, paragraphs, rules, tables and images, so the scrollbar needs a
    // per-block height estimate for the blocks it has not laid out yet.
    val itemSizeHints = remember(blocks) { blocks.map { it.estimatedHeightHint() } }

    val isAtTop by remember {
        derivedStateOf {
            scrollState.firstVisibleItemIndex == 0 && scrollState.firstVisibleItemScrollOffset == 0
        }
    }

    // Keep screen on while in the reader
    if (!isPreview) {
        DisposableEffect(Unit) {
            val window = (context as? Activity)?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // Handle system bars visibility
    LaunchedEffect(isControlsVisible) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)

        if (isControlsVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    LaunchedEffect(uiState.isPlaying, isControlsVisible, lastInteractionTrigger, isAtTop, autoFullscreen) {
        if (isAtTop) {
            isControlsVisible = true
        } else if (uiState.isPlaying && autoFullscreen) {
            if (isControlsVisible) {
                delay(5.seconds)
                isControlsVisible = false
            }
        } else if (!autoFullscreen) {
            isControlsVisible = true
        } else {
            isControlsVisible = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(tapToShowControls) {
                if (!tapToShowControls) return@pointerInput
                awaitEachGesture {
                    // React once per gesture (on pointer down) instead of on every pointer event,
                    // so dragging does not churn state on each move.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // The Initial pass runs before the paragraphs below, which seek to the tapped
                    // word from the Main pass. A tap that only brings the hidden controls back must
                    // not also move playback into the word under the finger, so it consumes the
                    // down event before any of those detectors see it. Subsequent moves are left
                    // alone, so a drag that starts while the controls are hidden still scrolls.
                    if (!isControlsVisible) {
                        down.consume()
                    }
                    isControlsVisible = true
                    lastInteractionTrigger++
                }
            },
    ) {
        var isFollowing by remember(article.id) { mutableStateOf(true) }

        ReaderContentList(
            article = article,
            blocks = blocks,
            uiState = uiState,
            scrollState = scrollState,
            readerFontFamily = readerFontFamily,
            readerFontSize = readerFontSize,
            lineSpacing = lineSpacing,
            topPadding = readerTopPadding,
            bottomPadding = ReaderBottomPadding,
            isFollowing = isFollowing,
            onFollowingChange = { isFollowing = it },
            onControlsVisibleChange = { isControlsVisible = it },
            onInteractionTrigger = { lastInteractionTrigger++ },
            onSeekToWord = onSeekToWord,
        )

        val fabBottomPadding by animateDpAsState(
            targetValue = if (isControlsVisible) 150.dp else 40.dp,
            label = "fabBottomPadding",
        )

        ReaderFab(
            modifier = Modifier.align(Alignment.BottomEnd),
            isVisible = !isFollowing && isControlsVisible,
            onClick = { isFollowing = true },
            bottomPadding = fabBottomPadding,
        )

        ReaderTopBar(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .onGloballyPositioned { coordinates ->
                    val height = with(density) { coordinates.size.height.toDp() }
                    topBarHeight = height
                    readerTopPadding = maxOf(readerTopPadding, height + spacing.inlineGap)
                },
            article = article,
            isControlsVisible = isControlsVisible,
            onBack = onBack,
            onMenuExpandChange = { isMenuExpanded = it },
            isMenuExpanded = isMenuExpanded,
            onSearchClick = { isSearchSheetVisible = true },
            onToggleFavorite = onToggleFavorite,
            onSleepTimerClick = { isSleepTimerSheetVisible = true },
            sleepTimerMillis = uiState.sleepTimerMillisLeft,
        )

        ReaderPlaybackControls(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onGloballyPositioned { coordinates ->
                    playbackControlsHeight = with(density) { coordinates.size.height.toDp() }
                },
            uiState = uiState,
            isControlsVisible = isControlsVisible,
            onTogglePlayPause = onTogglePlayPause,
            onSkipForward = onSkipForward,
            onSkipBackward = onSkipBackward,
            onSkipNext = onSkipNext,
            onCycleSpeed = onCycleSpeed,
        )

        NarraScrollbar(
            lazyListState = scrollState,
            topPadding = topBarHeight + spacing.inlineGap,
            bottomPadding = playbackControlsHeight + spacing.inlineGap,
            itemSizeHints = itemSizeHints,
            onInteraction = {
                isFollowing = false
                isControlsVisible = true
                lastInteractionTrigger++
            },
        )

        if (isSleepTimerSheetVisible) {
            ReaderSleepTimerSheet(
                onDismiss = { isSleepTimerSheetVisible = false },
                onSetTimer = onSetSleepTimer,
            )
        }

        if (isSearchSheetVisible) {
            ReaderSearchSheet(
                uiState = uiState,
                onDismiss = {
                    isSearchSheetVisible = false
                    onSetSearchQuery("")
                },
                onSearchQueryChange = onSetSearchQuery,
                onResultClick = { result ->
                    onSeekToWord(result.paragraphIndex, result.wordRange)
                    isFollowing = true
                },
            )
        }
    }
}

@Composable
fun ReaderFab(
    modifier: Modifier = Modifier,
    isVisible: Boolean,
    onClick: () -> Unit,
    bottomPadding: androidx.compose.ui.unit.Dp,
) {
    val spacing = LocalNarraSpacing.current

    AnimatedVisibility(
        visible = isVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = bottomPadding, end = spacing.readerHorizontal),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(56.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
        ) {
            Icon(
                imageVector = Icons.Default.CenterFocusStrong,
                contentDescription = stringResource(R.string.reader_scroll_to_current_position),
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSleepTimerSheet(
    onDismiss: () -> Unit,
    onSetTimer: (Int?) -> Unit,
) {
    val spacing = LocalNarraSpacing.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = spacing.sheetPadding),
        ) {
            Text(
                text = stringResource(R.string.reader_sleep_timer),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(spacing.sheetPadding),
            )

            val options = listOf(
                stringResource(R.string.action_off) to null,
                stringResource(R.string.unit_5_minutes) to 5,
                stringResource(R.string.unit_15_minutes) to 15,
                stringResource(R.string.unit_30_minutes) to 30,
                stringResource(R.string.unit_45_minutes) to 45,
                stringResource(R.string.unit_1_hour) to 60,
            )

            options.forEach { (label, minutes) ->
                ListItem(
                    headlineContent = { Text(label) },
                    modifier = Modifier.clickable(role = Role.Button) {
                        onSetTimer(minutes)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSearchSheet(
    uiState: ReaderUiState,
    onDismiss: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onResultClick: (com.mienaiknife.narra.ui.viewmodels.SearchResult) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        modifier = Modifier.fillMaxHeight(0.8f),
    ) {
        val spacing = LocalNarraSpacing.current

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(spacing.sheetPadding),
                placeholder = { Text(stringResource(R.string.reader_search_placeholder)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_clear))
                        }
                    }
                },
                singleLine = true,
                shape = NarraTextFieldShape,
                colors = narraTextFieldColors(),
            )

            HorizontalDivider()

            Box(modifier = Modifier.weight(1f)) {
                val resultsListState = rememberLazyListState()

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = resultsListState,
                    contentPadding = PaddingValues(bottom = spacing.sheetPadding),
                ) {
                    itemsIndexed(
                        items = uiState.searchResults,
                        key = { _, result -> "${result.paragraphIndex}:${result.wordRange.first}-${result.wordRange.last}" },
                    ) { _, result ->
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = result.previewText,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            overlineContent = {
                                Text(stringResource(R.string.reader_paragraph_search_desc, result.paragraphIndex + 1))
                            },
                            modifier = Modifier.clickable(role = Role.Button) {
                                onResultClick(result)
                                onDismiss()
                            },
                        )
                    }

                    if (uiState.searchQuery.length >= 2 && uiState.searchResults.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.reader_no_results),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(spacing.statePadding),
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                NarraScrollbar(
                    lazyListState = resultsListState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        }
    }
}

@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    backgroundColor = 0xFF191919,
    showSystemUi = true,
)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_NO,
    showBackground = true,
    showSystemUi = true,
)
@Composable
fun ReaderScreenPreview() {
    val article = SampleArticles.sampleArticle1
    val blocks = remember(article.content) { HtmlParser.parse(article.content, article.url) }
    val fontFamily = getFontFamily("Roboto")
    NarraTheme(dynamicColor = false, fontFamily = fontFamily) {
        ReaderContent(
            uiState = ReaderUiState(
                article = article,
                blocks = blocks,
                isPlaying = true,
                playbackSpeed = 1.0f,
                currentPosition = 46000L,
                duration = 180000L,
                currentParagraphIndex = 1,
                currentWordRange = 330..334,
            ),
            readerFontFamily = androidx.compose.ui.text.font.FontFamily.Default,
            readerFontSize = 20f,
            lineSpacing = DEFAULT_LINE_SPACING,
            tapToShowControls = true,
            autoFullscreen = true,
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
}
