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
package com.mienaiknife.narra.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mienaiknife.narra.R
import com.mienaiknife.narra.domain.repository.ChimeImportResult
import com.mienaiknife.narra.domain.repository.ChimeRejection
import com.mienaiknife.narra.domain.repository.ChimeRepository
import com.mienaiknife.narra.playback.ChimePlayer
import com.mienaiknife.narra.playback.PlaybackSettingsManager
import com.mienaiknife.narra.ui.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.InputStream
import javax.inject.Inject

@HiltViewModel
class PlaybackSettingsViewModel
@Inject
constructor(
    private val settingsManager: PlaybackSettingsManager,
    private val chimeRepository: ChimeRepository,
    private val chimePlayer: ChimePlayer,
) : ViewModel() {
    private val _message = MutableStateFlow<UiText?>(null)
    val message: StateFlow<UiText?> = _message.asStateFlow()

    val uiState: StateFlow<PlaybackSettingsUiState> =
        combine(
            settingsManager.fastForwardSkipTime,
            settingsManager.rewindSkipTime,
            settingsManager.fastForwardHardwareButton,
            settingsManager.rewindHardwareButton,
            settingsManager.pauseOnDisconnect,
            settingsManager.pauseForInterruptions,
            settingsManager.autoPlayNext,
            settingsManager.playChimeAndTitle,
            settingsManager.customChimeName,
            settingsManager.readAltText,
            settingsManager.shortenHyperlinks,
        ) { flows: Array<Any?> ->
            PlaybackSettingsUiState(
                fastForwardSkipTime = flows[0] as String,
                rewindSkipTime = flows[1] as String,
                fastForwardHardwareButton = flows[2] as String,
                rewindHardwareButton = flows[3] as String,
                pauseOnDisconnect = flows[4] as Boolean,
                pauseForInterruptions = flows[5] as Boolean,
                autoPlayNext = flows[6] as Boolean,
                playChimeAndTitle = flows[7] as Boolean,
                customChimeName = flows[8] as String?,
                readAltText = flows[9] as Boolean,
                shortenHyperlinks = flows[10] as Boolean,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = PlaybackSettingsUiState(),
        )

    init {
        // The label lives in DataStore while the audio lives on disk, so a cleared data directory
        // can leave a name with no file behind it. Fall back to the built-in chime instead of
        // showing a selection that no longer plays.
        viewModelScope.launch {
            val name = settingsManager.customChimeName.first()
            if (name != null && chimeRepository.customChimeFile() == null) {
                settingsManager.setCustomChimeName(null)
            }
        }
    }

    fun setFastForwardSkipTime(time: String) {
        viewModelScope.launch {
            settingsManager.setFastForwardSkipTime(time)
        }
    }

    fun setRewindSkipTime(time: String) {
        viewModelScope.launch {
            settingsManager.setRewindSkipTime(time)
        }
    }

    fun setFastForwardHardwareButton(action: String) {
        viewModelScope.launch {
            settingsManager.setFastForwardHardwareButton(action)
        }
    }

    fun setRewindHardwareButton(action: String) {
        viewModelScope.launch {
            settingsManager.setRewindHardwareButton(action)
        }
    }

    fun setPauseOnDisconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setPauseOnDisconnect(enabled)
        }
    }

    fun setPauseForInterruptions(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setPauseForInterruptions(enabled)
        }
    }

    fun setAutoPlayNext(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setAutoPlayNext(enabled)
        }
    }

    fun setPlayChimeAndTitle(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setPlayChimeAndTitle(enabled)
        }
    }

    /**
     * Stores the audio behind [input] as the custom chime and plays it back so the user hears what
     * they picked. Files that cannot be used leave the previous selection in place.
     */
    fun setCustomChime(displayName: String, input: InputStream) {
        viewModelScope.launch {
            val result = input.use { chimeRepository.importChime(displayName, it) }
            when (result) {
                is ChimeImportResult.Success -> {
                    settingsManager.setCustomChimeName(displayName)
                    chimePlayer.play()
                }
                is ChimeImportResult.Rejected -> {
                    _message.value = result.reason.toUiText()
                }
            }
        }
    }

    fun clearCustomChime() {
        viewModelScope.launch {
            chimeRepository.clearCustomChime()
            settingsManager.setCustomChimeName(null)
        }
    }

    fun previewChime() {
        viewModelScope.launch {
            chimePlayer.play()
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun setReadAltText(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setReadAltText(enabled)
        }
    }

    fun setShortenHyperlinks(enabled: Boolean) {
        viewModelScope.launch {
            settingsManager.setShortenHyperlinks(enabled)
        }
    }

    private fun ChimeRejection.toUiText(): UiText = when (this) {
        ChimeRejection.UNSUPPORTED_FORMAT -> UiText.StringResource(R.string.message_chime_unsupported_format)
        ChimeRejection.TOO_LARGE -> UiText.StringResource(R.string.message_chime_too_large)
        ChimeRejection.TOO_LONG -> UiText.StringResource(R.string.message_chime_too_long)
        ChimeRejection.UNREADABLE -> UiText.StringResource(R.string.message_chime_unreadable)
    }
}
