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

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.mienaiknife.narra.R
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.CustomPronunciation
import com.mienaiknife.narra.domain.models.PronunciationNotation
import com.mienaiknife.narra.domain.pronunciation.PronunciationValidator
import com.mienaiknife.narra.ui.components.BottomNavBar
import com.mienaiknife.narra.ui.components.NarraContentRow
import com.mienaiknife.narra.ui.components.NarraDropdownMenuItem
import com.mienaiknife.narra.ui.components.NarraScrollbar
import com.mienaiknife.narra.ui.components.NarraTextFieldShape
import com.mienaiknife.narra.ui.components.SettingsScaffold
import com.mienaiknife.narra.ui.components.SettingsSectionLabel
import com.mienaiknife.narra.ui.components.narraTextFieldColors
import com.mienaiknife.narra.ui.theme.LocalNarraSpacing
import com.mienaiknife.narra.ui.theme.NarraTheme
import com.mienaiknife.narra.ui.viewmodels.PronunciationsUiState
import com.mienaiknife.narra.ui.viewmodels.PronunciationsViewModel
import com.mienaiknife.narra.ui.viewmodels.toUiText

/** Validation errors that belong to the word field rather than the pronunciation field. */
private val WORD_VALIDATION_ERRORS = setOf(
    PronunciationValidator.Error.EMPTY_WORD,
    PronunciationValidator.Error.WORD_TOO_LONG,
    PronunciationValidator.Error.INVALID_WORD_CHARACTER,
)

@Composable
fun PronunciationsSettingsScreen(
    onBack: () -> Unit,
    viewModel: PronunciationsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let {
            Toast.makeText(context, it.asString(context), Toast.LENGTH_LONG).show()
            viewModel.clearErrorMessage()
        }
    }

    PronunciationsSettingsContent(
        uiState = uiState,
        onBack = onBack,
        onSave = { word, input, notation, original -> viewModel.save(word, input, notation, original) },
        onDelete = viewModel::delete,
        onPreview = viewModel::preview,
    )
}

@Composable
fun PronunciationsSettingsContent(
    uiState: PronunciationsUiState,
    onBack: () -> Unit,
    onSave: (String, String, PronunciationNotation, CustomPronunciation?) -> Unit,
    onDelete: (CustomPronunciation) -> Unit,
    onPreview: (CustomPronunciation) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editorEntry by remember { mutableStateOf<CustomPronunciation?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var entryToDelete by remember { mutableStateOf<CustomPronunciation?>(null) }
    val spacing = LocalNarraSpacing.current

    if (showEditor) {
        PronunciationEditorDialog(
            initialEntry = editorEntry,
            onDismiss = { showEditor = false },
            onSave = { word, input, notation ->
                onSave(word, input, notation, editorEntry)
                showEditor = false
            },
        )
    }

    entryToDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { entryToDelete = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            title = { Text(stringResource(R.string.settings_pronunciations_delete_title)) },
            text = {
                Text(
                    stringResource(R.string.settings_pronunciations_delete_message, entry.word),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(entry)
                        entryToDelete = null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { entryToDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_pronunciations_title),
        onBack = onBack,
        modifier = modifier,
        showInitProgress = uiState.engineState is TtsState.Initializing,
    ) {
        Text(
            text = stringResource(R.string.settings_pronunciations_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(spacing.layoutGap))

        Button(
            onClick = {
                editorEntry = null
                showEditor = true
            },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
            )
            Spacer(modifier = Modifier.width(spacing.inlineGap))
            Text(stringResource(R.string.settings_pronunciations_add))
        }

        SettingsSectionLabel(
            text = stringResource(R.string.settings_pronunciations_saved_section),
        )

        if (uiState.entries.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_pronunciations_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = spacing.layoutGap),
            )
        } else {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    uiState.entries.forEachIndexed { index, entry ->
                        PronunciationListItem(
                            entry = entry,
                            previewEnabled = uiState.previewEnabled,
                            onPreview = { onPreview(entry) },
                            onEdit = {
                                editorEntry = entry
                                showEditor = true
                            },
                            onDelete = { entryToDelete = entry },
                        )
                        if (index < uiState.entries.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = spacing.screenHorizontal),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * One saved pronunciation.
 *
 * Uses [NarraContentRow] rather than a Material 3 `ListItem` because the word, input notation, and
 * IPA lines make a three-line row, which `ListItem` top-aligns, leaving the padding under the text
 * larger than the padding above it. The content row centres the text block instead.
 */
@Composable
private fun PronunciationListItem(
    entry: CustomPronunciation,
    previewEnabled: Boolean,
    onPreview: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    NarraContentRow(
        modifier = Modifier.clickable(role = Role.Button, onClick = onEdit),
        trailingContent = {
            Row {
                IconButton(
                    onClick = onPreview,
                    enabled = previewEnabled,
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.settings_pronunciations_play_desc),
                    )
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.action_more_options),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_edit)) },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_delete)) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }
        },
    ) {
        Text(
            text = entry.word,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = entry.input,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (entry.ipa.isNotBlank()) {
            Text(
                text = stringResource(R.string.settings_pronunciations_ipa_preview, entry.ipa),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ValidationMessage(
    error: PronunciationValidator.Error,
    detail: String?,
) {
    Text(
        text = error.toUiText(detail).asString(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PronunciationEditorDialog(
    initialEntry: CustomPronunciation?,
    onDismiss: () -> Unit,
    onSave: (String, String, PronunciationNotation) -> Unit,
) {
    var word by remember(initialEntry) { mutableStateOf(initialEntry?.word.orEmpty()) }
    var input by remember(initialEntry) { mutableStateOf(initialEntry?.input.orEmpty()) }
    var notation by remember(initialEntry) {
        mutableStateOf(initialEntry?.notation ?: PronunciationNotation.ARPABET)
    }
    var notationExpanded by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val spacing = LocalNarraSpacing.current

    val validation = remember(word, input, notation) {
        PronunciationValidator.validate(word, input, notation)
    }
    val ipa = (validation as? PronunciationValidator.Result.Valid)?.ipa
    val canSave = validation is PronunciationValidator.Result.Valid
    val invalid = validation as? PronunciationValidator.Result.Invalid
    // Do not nag about a missing pronunciation until the user has started typing one.
    val shownError = invalid?.takeIf {
        word.isNotBlank() &&
            (it.error != PronunciationValidator.Error.EMPTY_PRONUNCIATION || input.isNotBlank())
    }
    val wordError = shownError?.takeIf { it.error in WORD_VALIDATION_ERRORS }
    val pronunciationError = shownError?.takeIf { it.error !in WORD_VALIDATION_ERRORS }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Text(
                stringResource(
                    if (initialEntry == null) {
                        R.string.settings_pronunciations_add
                    } else {
                        R.string.settings_pronunciations_edit
                    },
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.fieldGap),
            ) {
                OutlinedTextField(
                    value = word,
                    onValueChange = { word = it },
                    label = { Text(stringResource(R.string.settings_pronunciations_word)) },
                    singleLine = true,
                    isError = wordError != null,
                    shape = NarraTextFieldShape,
                    colors = narraTextFieldColors(),
                    supportingText = if (wordError != null) {
                        { ValidationMessage(wordError.error, wordError.detail) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                ExposedDropdownMenuBox(
                    expanded = notationExpanded,
                    onExpandedChange = { notationExpanded = it },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = notation.label(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.settings_pronunciations_notation)) },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = null,
                            )
                        },
                        singleLine = true,
                        shape = NarraTextFieldShape,
                        colors = narraTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    )
                    ExposedDropdownMenu(
                        expanded = notationExpanded,
                        onDismissRequest = { notationExpanded = false },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        PronunciationNotation.entries.forEach { option ->
                            NarraDropdownMenuItem(
                                label = option.label(),
                                selected = option == notation,
                                onClick = {
                                    notation = option
                                    notationExpanded = false
                                },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(stringResource(R.string.settings_pronunciations_input)) },
                    singleLine = true,
                    isError = pronunciationError != null,
                    shape = NarraTextFieldShape,
                    colors = narraTextFieldColors(),
                    supportingText = if (pronunciationError != null) {
                        { ValidationMessage(pronunciationError.error, pronunciationError.detail) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (ipa != null) {
                    Text(
                        text = stringResource(R.string.settings_pronunciations_ipa_preview, ipa),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                TextButton(
                    onClick = { showHelp = true },
                    contentPadding = PaddingValues(horizontal = 0.dp),
                ) {
                    Text(notation.helpLabel())
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(word, input, notation) },
                enabled = canSave,
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )

    if (showHelp) {
        PronunciationHelpDialog(
            notation = notation,
            onDismiss = { showHelp = false },
        )
    }
}

@Composable
private fun PronunciationNotation.label(): String = stringResource(
    when (this) {
        PronunciationNotation.ARPABET -> R.string.settings_pronunciations_notation_arpabet
        PronunciationNotation.XSAMPA -> R.string.settings_pronunciations_notation_xsampa
    },
)

@Composable
private fun PronunciationNotation.helpLabel(): String = stringResource(
    when (this) {
        PronunciationNotation.ARPABET -> R.string.settings_pronunciations_help_arpabet
        PronunciationNotation.XSAMPA -> R.string.settings_pronunciations_help_xsampa
    },
)

@Composable
private fun PronunciationNotation.helpTitle(): String = stringResource(
    when (this) {
        PronunciationNotation.ARPABET -> R.string.settings_pronunciations_help_title_arpabet
        PronunciationNotation.XSAMPA -> R.string.settings_pronunciations_help_title_xsampa
    },
)

@Composable
private fun PronunciationHelpDialog(
    notation: PronunciationNotation,
    onDismiss: () -> Unit,
) {
    val lines = stringArrayResource(
        when (notation) {
            PronunciationNotation.ARPABET -> R.array.settings_pronunciations_arpabet_help
            PronunciationNotation.XSAMPA -> R.array.settings_pronunciations_xsampa_help
        },
    )
    val parsedLines = remember(lines) { lines.map { AnnotatedString.fromHtml(it) } }
    // Each reference entry is its own Text, so with the theme's trimmed line-height style a
    // single-line entry is shorter or taller than a wrapped line depending on the font's metrics:
    // Roboto trims tighter than bodyMedium's 20 sp line height and OpenDyslexic3 does not. Keeping
    // the full line box on every entry's first and last line makes the gap between entries match
    // the gap between wrapped lines for both fonts.
    val baseStyle = MaterialTheme.typography.bodyMedium.copy(
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None,
        ),
    )
    val indentedStyle = baseStyle.copy(
        textIndent = TextIndent(firstLine = 0.sp, restLine = 24.sp),
    )
    val listState = rememberLazyListState()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text(notation.helpTitle()) },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 16.dp),
                ) {
                    itemsIndexed(parsedLines) { index, line ->
                        Text(
                            text = line,
                            style = if (index == 0) baseStyle else indentedStyle,
                        )
                    }
                }
                NarraScrollbar(
                    lazyListState = listState,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

@PreviewLightDark
@Composable
fun PronunciationsSettingsScreenPreview() {
    val navController = rememberNavController()
    val entries = listOf(
        CustomPronunciation(
            word = "Narra",
            input = "N AA1 R AH0",
            notation = PronunciationNotation.ARPABET,
            ipa = "n ˈ ɑː ɹ ə",
        ),
        CustomPronunciation(
            word = "Sherpa",
            input = "SH ER1 P AH0",
            notation = PronunciationNotation.ARPABET,
            ipa = "ʃ ˈ ɜː p ə",
        ),
        CustomPronunciation(
            word = "Kokoro",
            input = "K OW0 K AO1 R OW0",
            notation = PronunciationNotation.ARPABET,
            ipa = "k o ʊ k ˈ ɔː ɹ o ʊ",
        ),
    )

    NarraTheme(dynamicColor = false) {
        Scaffold(
            bottomBar = { BottomNavBar(navController) },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                PronunciationsSettingsContent(
                    uiState = PronunciationsUiState(
                        entries = entries,
                        engineState = TtsState.Ready,
                    ),
                    onBack = {},
                    onSave = { _, _, _, _ -> },
                    onDelete = {},
                    onPreview = {},
                )
            }
        }
    }
}
