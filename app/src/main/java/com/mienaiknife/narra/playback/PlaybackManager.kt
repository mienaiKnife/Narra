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
package com.mienaiknife.narra.playback

import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.mienaiknife.narra.R
import com.mienaiknife.narra.data.parsing.HtmlParser
import com.mienaiknife.narra.domain.TtsErrorReason
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.models.ContentBlock
import com.mienaiknife.narra.domain.repository.ArticleRepository
import com.mienaiknife.narra.service.PlaybackService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

@OptIn(UnstableApi::class)
@Singleton
class PlaybackManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val ttsPlayer: TtsPlayer,
    private val repository: ArticleRepository,
    private val chimePlayer: ChimePlayer,
    val settingsManager: PlaybackSettingsManager,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _currentArticle = MutableStateFlow<Article?>(null)
    val currentArticle: StateFlow<Article?> = _currentArticle.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _currentParagraphIndex = MutableStateFlow(0)
    val currentParagraphIndex: StateFlow<Int> = _currentParagraphIndex.asStateFlow()

    private val _currentWordRange = MutableStateFlow<IntRange?>(null)
    val currentWordRange: StateFlow<IntRange?> = _currentWordRange.asStateFlow()

    private val _sleepTimerMillisLeft = MutableStateFlow<Long?>(null)
    val sleepTimerMillisLeft: StateFlow<Long?> = _sleepTimerMillisLeft.asStateFlow()

    private var sleepTimerJob: kotlinx.coroutines.Job? = null
    private var transitionJob: kotlinx.coroutines.Job? = null
    private var progressJob: kotlinx.coroutines.Job? = null

    /**
     * Set when play is requested before the last article has been restored, which happens when a
     * widget or media-button action cold-starts the process. The restored article is initially
     * loaded with `playWhenReady = false`, so without this the two actions race and playback stays
     * paused.
     */
    private var pendingPlayRequest = false

    /**
     * True while a finished article is being replaced by the next one in the queue.
     *
     * Finishing an article removes it from the queue, and [syncQueueToPlayer] normally treats a
     * current article that is no longer queued as one the user removed, clearing it. During an
     * automatic advance that clearing is premature: the reader observes a null article and closes
     * before the next one is ready. Keeping the old article current until [setCurrentArticle] swaps
     * it also keeps the mini-player and the media session metadata stable across the transition.
     */
    private var isAdvancingToNextArticle = false

    init {
        ttsPlayer.onSkipNext = { skipNext() }
        ttsPlayer.onSkipPrevious = { skipPrevious() }

        scope.launch {
            ttsPlayer.currentParagraphIndexFlow.collect { index ->
                _currentParagraphIndex.value = index
            }
        }

        scope.launch {
            ttsPlayer.currentWordRangeFlow.collect { range ->
                _currentWordRange.value = range
            }
        }

        scope.launch {
            settingsManager.lastArticleId.first()?.let { id ->
                val article = repository.getArticleById(id)
                if (article != null && article.isInQueue) {
                    setCurrentArticle(article, playWhenReady = false)
                }
            }
        }
    }

    private var queueArticles: List<Article> = emptyList()

    private fun startQueueSync() {
        // Observe queue changes and sync with TtsPlayer
        repository.getQueueArticles()
            .onEach { articles ->
                queueArticles = articles
                syncQueueToPlayer()
            }
            .launchIn(scope)
    }

    init {
        startQueueSync()

        scope.launch {
            ttsPlayer.engineState.collect { state ->
                if (state is TtsState.Error && state.reason == TtsErrorReason.NO_MODEL_SELECTED) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.error_no_tts_model_selected, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        ttsPlayer.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // TtsPlayer is a process-wide singleton and some ways to start it do not go through
                // togglePlayPause()/setCurrentArticle(): tapping a word in the reader calls
                // seekToWord(), which starts speaking on its own. Without PlaybackService there is
                // no MediaSession, and the system then sends Bluetooth buttons to the manifest
                // MediaButtonReceiver instead; on API 26+ that receiver drops every key except
                // PLAY, so the headset's play/pause appears dead while Narra is audibly playing.
                // Starting the service here keeps the session alive for every resume path.
                if (playWhenReady) startPlaybackService()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
                updateProgress()

                progressJob?.cancel()
                if (isPlaying) {
                    progressJob = scope.launch {
                        while (true) {
                            delay(1000.milliseconds)
                            _currentPosition.value = ttsPlayer.currentPosition
                            updateProgress()
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                _currentParagraphIndex.value = ttsPlayer.getParagraphIndex()
                _currentWordRange.value = ttsPlayer.getWordRange()
                // Take the position from the callback: reading `currentPosition` here can still
                // return the previous state's value, which left the reader's clock stale (and
                // unchanged after a seek while paused) even though the player had moved.
                _currentPosition.value = newPosition.contentPositionMs
                updateProgress()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _duration.value = ttsPlayer.duration
                _isBuffering.value = playbackState == Player.STATE_BUFFERING

                val finishedArticle = _currentArticle.value
                if (playbackState == Player.STATE_ENDED) {
                    // updateProgress() below marks the article finished, which removes it from the
                    // queue. Hold the current article until the auto-play decision and the next
                    // article's load are done, otherwise the queue observer clears it and the
                    // reader closes even though another article is about to start.
                    isAdvancingToNextArticle = true
                }

                updateProgress()

                if (playbackState == Player.STATE_ENDED) {
                    scope.launch {
                        if (settingsManager.autoPlayNext.first()) {
                            playNextArticle(isAutomatic = true)
                        } else {
                            try {
                                _isPlaying.value = false
                                ttsPlayer.releasePlaybackResources()
                                // Nothing follows, and auto-play is off: let the reader leave the
                                // finished article unless the user already picked another one.
                                if (_currentArticle.value?.id == finishedArticle?.id) {
                                    _currentArticle.value = null
                                }
                            } finally {
                                isAdvancingToNextArticle = false
                            }
                        }
                    }
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                _duration.value = ttsPlayer.duration
                updateProgress()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                _duration.value = ttsPlayer.duration
                _currentPosition.value = ttsPlayer.currentPosition
                updateProgress()
            }
        })
    }

    private var lastPersistenceTime = 0L
    private val PERSISTENCE_THRESHOLD_MS = 5000L

    private fun updateProgress() {
        val article = _currentArticle.value ?: return
        val duration = ttsPlayer.duration
        // Don't update if player doesn't have a valid duration yet,
        // UNLESS we are already finished, in which case we want to preserve that state.
        if (duration <= 0 && ttsPlayer.playbackState != Player.STATE_ENDED) return

        val playbackState = ttsPlayer.playbackState
        val currentPosition = ttsPlayer.currentPosition

        val progress = if (playbackState == Player.STATE_ENDED) {
            1f
        } else {
            (currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 0.999f)
        }

        val currentPara = ttsPlayer.getParagraphIndex()
        val currentRange = ttsPlayer.getWordRange()
        val currentWordOffset = if (playbackState == Player.STATE_ENDED) 0 else currentRange?.first ?: 0

        val currentTime = System.currentTimeMillis()
        if (playbackState == Player.STATE_ENDED || currentTime - lastPersistenceTime >= PERSISTENCE_THRESHOLD_MS) {
            lastPersistenceTime = currentTime
            scope.launch {
                withContext(kotlinx.coroutines.NonCancellable) {
                    repository.updateArticleProgress(
                        article.id,
                        progress,
                        if (playbackState == Player.STATE_ENDED) 0 else currentPara,
                        currentWordOffset,
                    )
                }
            }
        }
    }

    private fun syncQueueToPlayer() {
        if (queueArticles.isEmpty()) return

        val currentItems = (0 until ttsPlayer.mediaItemCount).map { ttsPlayer.getMediaItemAt(it) }
        val newItems = queueArticles.map { article ->
            val artworkUri = article.artworkUri()
            MediaItem.Builder()
                .setMediaId(article.id)
                .setUri("tts://${article.id}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(article.title)
                        .setSubtitle(article.source)
                        .setArtist(article.source)
                        .setAlbumTitle(article.source)
                        .setAlbumArtist(article.source)
                        .setDisplayTitle(article.title)
                        .setArtworkUri(artworkUri)
                        .setIsPlayable(true)
                        .build(),
                )
                .build()
        }

        // Simple sync logic: if the IDs don't match, replace the playlist
        // In a more advanced version, we'd use move/add/remove for smoother transitions
        val currentIds = currentItems.map { it.mediaId }
        val newIds = newItems.map { it.mediaId }

        if (currentIds != newIds) {
            val currentArticleId = _currentArticle.value?.id
            val newIndex = if (currentArticleId != null) newIds.indexOf(currentArticleId) else -1

            if (newIndex != -1) {
                // Use the 3-argument setMediaItems to ensure the correct index is selected atomically
                // to prevent the notification from briefly showing metadata for the wrong item (index 0).
                ttsPlayer.setMediaItems(newItems, newIndex, ttsPlayer.currentPosition)
            } else {
                ttsPlayer.setMediaItems(newItems)
            }

            // Force a state report to ensure the notification metadata is refreshed immediately
            ttsPlayer.triggerStateInvalidation()
        }

        // If current article is no longer in queue, clear it (unless currently playing or a
        // transition is about to swap in the next article).
        val current = _currentArticle.value
        if (!isAdvancingToNextArticle && current != null && !queueArticles.any { it.id == current.id } && !ttsPlayer.isPlaying) {
            _currentArticle.value = null
        }
    }

    private fun startPlaybackService(action: String? = null) {
        val intent = Intent(context, PlaybackService::class.java).apply {
            if (action != null) this.action = action
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    fun setCurrentArticle(
        article: Article,
        blocks: List<ContentBlock>? = null,
        playWhenReady: Boolean = true,
        isAutomatic: Boolean = false,
    ) {
        val isSameArticle = _currentArticle.value?.id == article.id
        val isContentNowAvailable = _currentArticle.value?.content.isNullOrEmpty() && article.content.isNotEmpty()

        if (!isSameArticle || isContentNowAvailable) {
            transitionJob?.cancel()

            _currentArticle.value = article
            scope.launch {
                repository.updateArticleProgress(
                    article.id,
                    article.progress ?: 0f,
                    article.currentParagraphIndex,
                    article.currentWordOffset,
                    article.duration,
                )
                settingsManager.setLastArticleId(article.id)
            }
            _duration.value = 0L // TTS doesn't have fixed duration
            _currentPosition.value = 0L
            _currentParagraphIndex.value = article.currentParagraphIndex
            _currentWordRange.value = article.currentWordOffset.let { it until it + 1 } // Placeholder until TtsPlayer refines it

            transitionJob = scope.launch {
                // List queries return lightweight articles without the HTML body, so resolve it
                // before parsing. Room dispatches suspend queries to its own executor, keeping
                // the main thread free while the content is read.
                val playableArticle =
                    if (article.content.isEmpty()) {
                        withContext(Dispatchers.IO) { repository.getArticleById(article.id) }
                            ?: article
                    } else {
                        article
                    }
                if (playableArticle.content.isNotEmpty()) {
                    // Keep the full article so restarts and the reader have the body available.
                    _currentArticle.value = playableArticle
                }

                val actualBlocks = withContext(Dispatchers.Default) {
                    blocks ?: HtmlParser.parse(playableArticle.content, playableArticle.url)
                }

                val readAltText = settingsManager.readAltText.first()
                val shortenHyperlinks = settingsManager.shortenHyperlinks.first()

                val ttsSpeakables = withContext(Dispatchers.Default) {
                    SpeakableContentConverter.convert(context, actualBlocks, readAltText, shortenHyperlinks)
                }

                val shouldPlay = playWhenReady || pendingPlayRequest
                if (shouldPlay) pendingPlayRequest = false

                if (isAutomatic && playWhenReady) {
                    // Set up player state BEFORE starting the service to ensure Media3 has metadata immediately
                    ttsPlayer.speak(playableArticle, ttsSpeakables, playWhenReady = false)
                    startPlaybackService()

                    val playChimeAndTitle = settingsManager.playChimeAndTitle.first()

                    if (playChimeAndTitle) {
                        try {
                            // Request audio focus before playing chime and announcement
                            ttsPlayer.requestAudioFocus()

                            chimePlayer.play()
                            // Small delay to let the chime breathe
                            delay(300.milliseconds)

                            // Announcements usually sound better at normal speed even if the article is fast
                            val currentSpeed = _playbackSpeed.value
                            if (currentSpeed != 1.0f) ttsPlayer.setPlaybackSpeed(1.0f)

                            ttsPlayer.speakAnnouncement(context.getString(R.string.reader_now_playing, playableArticle.title))

                            // Wait for the announcement to start and then finish
                            // Increased timeout to 10s for slow TTS engines
                            withTimeoutOrNull(10000.milliseconds) {
                                // Wait for Speaking state with "announcement" ID
                                ttsPlayer.engineState.first {
                                    it is TtsState.Speaking && it.utteranceId == "announcement"
                                }
                                // Then wait for the announcement's Finished state
                                ttsPlayer.engineState.first {
                                    it is TtsState.Finished && it.utteranceId == "announcement"
                                }
                            }

                            delay(500.milliseconds) // Brief pause after announcement

                            // Restore speed for the actual content
                            if (currentSpeed != 1.0f) {
                                ttsPlayer.setPlaybackSpeed(currentSpeed)
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("PlaybackManager", "Error during autoplay transition", e)
                        }
                    }

                    // Now start the actual article content
                    ttsPlayer.play()
                } else {
                    if (shouldPlay) {
                        ttsPlayer.speak(playableArticle, ttsSpeakables, playWhenReady = true)
                        startPlaybackService()
                    } else {
                        ttsPlayer.speak(playableArticle, ttsSpeakables, playWhenReady = false)
                    }
                }
            }
        } else {
            // If it's the same article, just update the article metadata (like favorite status)
            // but DON'T reset the paragraph index or position.
            _currentArticle.value = article

            // If playWhenReady is true and we're not already playing, start it
            if (playWhenReady && !ttsPlayer.isPlaying) {
                startPlaybackService()
                ttsPlayer.play()
            }
        }
    }

    private fun playNextArticle(isAutomatic: Boolean = false) {
        val finishedArticle = _currentArticle.value ?: run {
            isAdvancingToNextArticle = false
            return
        }
        // Marking the finished article removes it from the queue; keep it current until the next
        // one is swapped in so the reader and mini-player do not clear in between.
        isAdvancingToNextArticle = true
        scope.launch {
            try {
                // Find the next article in the queue
                val queue = repository.getQueueArticles().first()
                val currentIndex = queue.indexOfFirst { it.id == finishedArticle.id }

                val nextArticle = if (currentIndex != -1 && currentIndex < queue.size - 1) {
                    queue[currentIndex + 1]
                } else {
                    // If it's already removed or was the last one, try to find the next one by queue order
                    queue.firstOrNull { it.queueOrder > finishedArticle.queueOrder }
                }

                if (nextArticle != null) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        repository.markAsFinished(finishedArticle.id)
                    }
                    setCurrentArticle(nextArticle, isAutomatic = isAutomatic)
                } else {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        repository.markAsFinished(finishedArticle.id)
                    }
                    _currentArticle.value = null
                    _isPlaying.value = false
                    // Queue finished, stop player and release locks
                    ttsPlayer.stop()
                }
            } finally {
                isAdvancingToNextArticle = false
            }
        }
    }

    fun stop() {
        transitionJob?.cancel()
        pendingPlayRequest = false
        // stop() (unlike pause()) abandons audio focus and clears the playback state
        ttsPlayer.stop()
        _currentArticle.value = null
        _isPlaying.value = false
    }

    fun togglePlayPause() {
        if (_currentArticle.value == null) {
            // A widget/media action can cold-start the process before the last article is restored.
            // Start the service now and let setCurrentArticle() honor the request once preparation
            // finishes; toggling the player here would be overwritten by the paused restore.
            if (pendingPlayRequest || ttsPlayer.playWhenReady) {
                pendingPlayRequest = false
                ttsPlayer.pause()
            } else {
                pendingPlayRequest = true
                startPlaybackService()
            }
            return
        }

        if (!ttsPlayer.isPlaying && !ttsPlayer.playWhenReady) {
            startPlaybackService()
        }
        if (ttsPlayer.isPlaying || ttsPlayer.playWhenReady || transitionJob?.isActive == true) {
            transitionJob?.cancel()
            ttsPlayer.pause()
        } else {
            ttsPlayer.play()
        }
    }

    fun seekToWord(paragraphIndex: Int, wordRange: IntRange) {
        _currentParagraphIndex.value = paragraphIndex
        _currentWordRange.value = wordRange
        ttsPlayer.seekToWord(paragraphIndex, wordRange)
    }

    fun skipForward() {
        ttsPlayer.seekForward()
    }

    fun skipBackward() {
        ttsPlayer.seekBack()
    }

    fun skipNext() {
        playNextArticle()
    }

    fun skipPrevious() {
        val article = _currentArticle.value ?: return
        // If we are more than 3 seconds in, just restart current article
        if (ttsPlayer.currentPosition > 3000) {
            restartCurrentArticle(article)
        } else {
            playPreviousArticle()
        }
    }

    private fun restartCurrentArticle(article: Article) {
        scope.launch {
            // The current article can still be a contentless list summary (for example when a
            // restart happens before the first transition finished loading the body).
            val playableArticle =
                if (article.content.isEmpty()) {
                    withContext(Dispatchers.IO) { repository.getArticleById(article.id) } ?: article
                } else {
                    article
                }
            val blocks = withContext(Dispatchers.Default) {
                HtmlParser.parse(playableArticle.content, playableArticle.url)
            }

            val readAltText = settingsManager.readAltText.first()
            val shortenHyperlinks = settingsManager.shortenHyperlinks.first()

            val ttsSpeakables = withContext(Dispatchers.Default) {
                SpeakableContentConverter.convert(context, blocks, readAltText, shortenHyperlinks)
            }
            repository.updateArticleProgress(article.id, 0f, 0, 0)
            ttsPlayer.speak(
                playableArticle.copy(
                    currentParagraphIndex = 0,
                    currentWordOffset = 0,
                    progress = 0f,
                ),
                ttsSpeakables,
                ttsPlayer.playWhenReady,
            )
        }
    }

    private fun playPreviousArticle() {
        val current = _currentArticle.value ?: return
        scope.launch {
            val queue = repository.getQueueArticles().first()
            val currentIndex = queue.indexOfFirst { it.id == current.id }

            val prevArticle = if (currentIndex > 0) {
                queue[currentIndex - 1]
            } else {
                null
            }

            if (prevArticle != null) {
                setCurrentArticle(prevArticle)
            } else {
                // Restart current if no previous
                restartCurrentArticle(current)
            }
        }
    }

    fun cycleSpeed() {
        val nextSpeed = when (_playbackSpeed.value) {
            1.0f -> 1.25f
            1.25f -> 1.5f
            1.5f -> 2.0f
            2.0f -> 0.75f
            else -> 1.0f
        }
        _playbackSpeed.value = nextSpeed
        ttsPlayer.setPlaybackSpeed(nextSpeed)
    }

    /**
     * Handles hardware media button presses for Next/Previous based on settings.
     */
    fun handleHardwareButton(isNext: Boolean) {
        scope.launch {
            if (isNext) {
                val action = HardwareButtonAction.fromKey(settingsManager.fastForwardHardwareButton.first())
                android.util.Log.d("PlaybackManager", "Handling hardware Next: ${action?.key}")
                when (action) {
                    HardwareButtonAction.SKIP_ARTICLE -> skipNext()
                    HardwareButtonAction.RESTART_ARTICLE -> restartCurrentArticleIfAvailable()
                    HardwareButtonAction.FAST_FORWARD, HardwareButtonAction.REWIND, null -> skipForward()
                }
            } else {
                val action = HardwareButtonAction.fromKey(settingsManager.rewindHardwareButton.first())
                android.util.Log.d("PlaybackManager", "Handling hardware Previous: ${action?.key}")
                when (action) {
                    HardwareButtonAction.SKIP_ARTICLE -> skipPrevious()
                    HardwareButtonAction.RESTART_ARTICLE -> restartCurrentArticleIfAvailable()
                    HardwareButtonAction.REWIND, HardwareButtonAction.FAST_FORWARD, null -> skipBackward()
                }
            }
        }
    }

    private fun restartCurrentArticleIfAvailable() {
        _currentArticle.value?.let { restartCurrentArticle(it) }
    }

    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null) {
            _sleepTimerMillisLeft.value = null
            return
        }

        _sleepTimerMillisLeft.value = minutes * 60 * 1000L
        sleepTimerJob = scope.launch {
            while ((_sleepTimerMillisLeft.value ?: 0) > 0) {
                delay(1000.milliseconds)
                _sleepTimerMillisLeft.value = (_sleepTimerMillisLeft.value ?: 0) - 1000
            }
            _sleepTimerMillisLeft.value = 0
            ttsPlayer.pause()
        }
    }
}
