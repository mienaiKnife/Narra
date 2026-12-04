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
import com.mienaiknife.narra.data.models.SortOption
import com.mienaiknife.narra.data.models.sortedWithOption
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.repository.ArticleRepository
import com.mienaiknife.narra.domain.repository.FeedRepository
import com.mienaiknife.narra.playback.PlaybackManager
import com.mienaiknife.narra.ui.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class QueueViewModel @Inject constructor(
    private val repository: ArticleRepository,
    private val feedRepository: FeedRepository,
    private val playbackManager: PlaybackManager,
) : ViewModel() {

    private val _uiEvent = MutableSharedFlow<UiEvent>()
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    sealed class UiEvent {
        data class ShowSnackbar(val uiText: UiText) : UiEvent()
    }

    private val _isRefreshing = MutableStateFlow(false)
    private val _sortOption = MutableStateFlow(SortOption.MANUAL)
    private val _keepSorted = MutableStateFlow(false)
    private val _downloadingArticleIds = MutableStateFlow<Set<String>>(emptySet())

    private data class PlaybackState(
        val currentArticle: Article?,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val playbackSpeed: Float,
    )

    val uiState: StateFlow<QueueUiState> = combine(
        repository.getQueueArticles(),
        combine(_isRefreshing, _sortOption, _keepSorted) { refreshing, sort, keep ->
            Triple(refreshing, sort, keep)
        },
        _downloadingArticleIds,
        combine(
            playbackManager.currentArticle,
            playbackManager.isPlaying,
            playbackManager.isBuffering,
            playbackManager.playbackSpeed,
            ::PlaybackState,
        ),
    ) { articles, settings, downloadingIds, playback ->
        val (isRefreshing, sort, keep) = settings

        val sortedArticles = if (keep) {
            articles.sortedWithOption(sort)
        } else {
            articles
        }

        val totalRemainingTimeMs = sortedArticles.sumOf { article ->
            val nominalDuration = article.duration ?: 0L
            val adjustedDuration = (nominalDuration / playback.playbackSpeed).toLong()
            val progress = article.progress ?: 0f
            (adjustedDuration * (1f - progress)).toLong()
        }

        QueueUiState.Success(
            articles = sortedArticles,
            isRefreshing = isRefreshing,
            sortOption = sort,
            keepSorted = keep,
            currentArticle = playback.currentArticle,
            isPlaying = playback.isPlaying,
            isBuffering = playback.isBuffering,
            playbackSpeed = playback.playbackSpeed,
            downloadingArticleIds = downloadingIds,
            totalRemainingTimeMs = totalRemainingTimeMs,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = QueueUiState.Loading,
    )

    fun setSortOption(option: SortOption) {
        val finalOption = option.selectedFrom(_sortOption.value)
        _sortOption.value = finalOption
        if (!_keepSorted.value) {
            viewModelScope.launch {
                applyOneTimeSort(finalOption)
            }
        }
    }

    fun setKeepSorted(keep: Boolean) {
        _keepSorted.value = keep
        if (!keep) {
            _sortOption.value = SortOption.MANUAL
        }
    }

    private suspend fun applyOneTimeSort(option: SortOption) {
        val currentArticles = repository.getQueueArticles().first()
        val sortedArticles = currentArticles.sortedWithOption(option)

        // Apply this order to the database
        repository.updateQueueOrder(sortedArticles.map { it.id })
    }

    fun onPlayPauseClick(article: Article) {
        val currentState = uiState.value
        if (currentState is QueueUiState.Success && currentState.currentArticle?.id == article.id) {
            playbackManager.togglePlayPause()
        } else {
            playbackManager.setCurrentArticle(article)
        }
    }

    fun removeFromQueue(article: Article) {
        viewModelScope.launch {
            repository.removeFromQueue(article.id)
        }
    }

    fun togglePlayedStatus(article: Article) {
        viewModelScope.launch {
            if (article.progress == 1f) {
                repository.markAsUnplayed(article.id)
                repository.addToQueue(article.id).onFailure { error ->
                    _uiEvent.emit(UiEvent.ShowSnackbar(UiText.fromError(error)))
                }
            } else {
                val currentState = uiState.value as? QueueUiState.Success ?: return@launch
                val isCurrentlyPlaying = currentState.currentArticle?.id == article.id
                val nextArticle = if (isCurrentlyPlaying) {
                    val currentList = currentState.articles
                    val currentIndex = currentList.indexOfFirst { it.id == article.id }
                    if (currentIndex != -1 && currentIndex < currentList.size - 1) {
                        currentList[currentIndex + 1]
                    } else {
                        null
                    }
                } else {
                    null
                }

                repository.markAsPlayed(article.id)

                if (isCurrentlyPlaying) {
                    if (nextArticle != null) {
                        onPlayPauseClick(nextArticle)
                    } else {
                        playbackManager.stop()
                    }
                }
            }
        }
    }

    fun addToQueue(articleId: String) {
        viewModelScope.launch {
            _downloadingArticleIds.value += articleId
            repository.addToQueue(articleId).onFailure { error ->
                _uiEvent.emit(UiEvent.ShowSnackbar(UiText.fromError(error)))
            }.also {
                _downloadingArticleIds.value -= articleId
            }
        }
    }

    fun clearQueue() {
        viewModelScope.launch {
            repository.clearQueue()
        }
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch {
            _keepSorted.value = false
            _sortOption.value = SortOption.MANUAL
            repository.reorderQueue(fromIndex, toIndex)
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _isRefreshing.value = true
            feedRepository.refreshFeeds().onFailure { error ->
                _uiEvent.emit(UiEvent.ShowSnackbar(UiText.fromError(error)))
            }
            _isRefreshing.value = false
        }
    }
}
