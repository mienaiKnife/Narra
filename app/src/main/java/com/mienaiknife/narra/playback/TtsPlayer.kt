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
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.mienaiknife.narra.R
import com.mienaiknife.narra.domain.TtsEngine
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.models.SpeakableText
import com.mienaiknife.narra.domain.models.isHighlightSeparatorAt
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A custom Media3 Player implementation that wraps a TtsEngine using SimpleBasePlayer.
 */
@UnstableApi
@Singleton
class TtsPlayer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val ttsEngine: TtsEngine,
    settingsManager: PlaybackSettingsManager,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isInvalidationPending = false

    /**
     * The command set never changes, so it is built once instead of on every [getState] call, which
     * runs on each spoken word.
     */
    private val availableCommands: Player.Commands = Player.Commands.Builder()
        .addAll(
            COMMAND_PLAY_PAUSE,
            COMMAND_PREPARE,
            COMMAND_STOP,
            COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_MEDIA_ITEM,
            COMMAND_SEEK_BACK,
            COMMAND_SEEK_FORWARD,
            COMMAND_SET_SPEED_AND_PITCH,
            COMMAND_SET_SHUFFLE_MODE,
            COMMAND_SET_REPEAT_MODE,
            COMMAND_GET_CURRENT_MEDIA_ITEM,
            COMMAND_GET_TIMELINE,
            COMMAND_GET_METADATA,
            COMMAND_SET_PLAYLIST_METADATA,
            COMMAND_SET_MEDIA_ITEM,
            COMMAND_CHANGE_MEDIA_ITEMS,
            COMMAND_GET_AUDIO_ATTRIBUTES,
            COMMAND_GET_VOLUME,
            COMMAND_GET_DEVICE_VOLUME,
            COMMAND_SET_VOLUME,
            COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            COMMAND_GET_TRACKS,
            COMMAND_RELEASE,
        )
        .build()

    /**
     * Inputs of the derived playlist of [MediaItemData]. [getState] runs on every spoken word and
     * used to rebuild that list each time; it only has to be rebuilt when one of these changes.
     */
    private data class PlaylistSnapshot(
        val mediaRevision: Int,
        val currentItemIndex: Int,
        val isPreparing: Boolean,
        val totalDurationMs: Long,
        val hasParagraphs: Boolean,
    )

    /** Bumped whenever [mediaItems], [_currentMediaItem] change. */
    private var mediaRevision = 0

    private var cachedPlaylistSnapshot: PlaylistSnapshot? = null
    private var cachedPlaylist: List<MediaItemData> = emptyList()

    private fun throttleInvalidateState() {
        if (!isInvalidationPending) {
            isInvalidationPending = true
            mainHandler.post {
                isInvalidationPending = false
                invalidateState()
            }
        }
    }

    var onSkipNext: (() -> Unit)? = null
    var onSkipPrevious: (() -> Unit)? = null

    val engineState: StateFlow<TtsState> = ttsEngine.state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var _playWhenReady = false
    private var _playbackState = STATE_IDLE
    private var _currentMediaItem: MediaItem? = null
    private var _playbackParameters = PlaybackParameters.DEFAULT
    private var _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
    private var _playerError: PlaybackException? = null

    private var paragraphs: List<SpeakableText> = emptyList()
    private val _currentParagraphIndexFlow = MutableStateFlow(0)
    val currentParagraphIndexFlow = _currentParagraphIndexFlow.asStateFlow()
    var currentParagraphIndex: Int
        get() = _currentParagraphIndexFlow.value
        set(value) {
            _currentParagraphIndexFlow.value = value
        }

    private val _currentWordRangeFlow = MutableStateFlow<IntRange?>(null)
    val currentWordRangeFlow = _currentWordRangeFlow.asStateFlow()
    var currentWordRange: IntRange?
        get() = _currentWordRangeFlow.value
        set(value) {
            _currentWordRangeFlow.value = value
        }

    private var resumeWordOffset = 0
    private var baseWordOffset = 0
    private var isEngineSpeaking = false
    private var isPreparing = false

    /**
     * Whether a paragraph has been handed to the engine but has not started producing audio yet.
     *
     * Sherpa-ONNX can take a noticeable amount of time to synthesize the first sentence, and even
     * Android TTS may queue the request while it initializes. Without this flag the player reports
     * [STATE_READY] as soon as [speakInternal] hands the text over, so `isPlaying` becomes true and
     * the play/pause control shows the pause icon while the user hears silence. [getState] reports
     * [STATE_BUFFERING] until [TtsState.Speaking] (or an error/end) proves audio actually started.
     * It only covers the start of a playback session, not the normal look-ahead gaps between
     * paragraphs, so the UI does not flicker on every paragraph boundary.
     */
    private var isAwaitingEngineStart = false
    private var _pauseForInterruptions = true
    private var _pauseOnDisconnect = true
    private var isDucking = false

    /**
     * Estimated real-time duration/position mapping for the loaded article. Rebuilt whenever the
     * paragraph list changes; see [PlaybackTimeline] for why the unit has to be real milliseconds.
     */
    private var timeline = PlaybackTimeline(emptyList())

    /**
     * Keeps a bounded window of paragraphs queued ahead of playback instead of the whole article;
     * see [ParagraphLookAhead] and [PARAGRAPH_LOOK_AHEAD_MS].
     */
    private var paragraphLookAhead = lookAheadFor(emptyList())

    private var _seekForwardIncrement = 15000L
    private var _seekBackIncrement = 15000L

    private val mediaItems: MutableList<MediaItem> = mutableListOf()
    private var currentItemIndex = 0

    private val audioFocusManager = AudioFocusManager(context) { focusChange ->
        Log.d("TtsPlayer", "onFocusChange: $focusChange")
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                val wasSuppressed = _playbackSuppressionReason != PLAYBACK_SUPPRESSION_REASON_NONE
                _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                restoreVolumeAfterDuck()
                if (_playWhenReady && wasSuppressed) {
                    resumeInternal()
                }
                invalidateState()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                restoreVolumeAfterDuck()
                _playWhenReady = false
                _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                pauseInternal()
                invalidateState()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (_playWhenReady) {
                    _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    pauseInternal()
                    invalidateState()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (_playWhenReady && !_pauseForInterruptions) {
                    // Keep playing but lower the volume for notification sounds.
                    isDucking = true
                    ttsEngine.setVolume(VOLUME_DUCKED)
                    invalidateState()
                } else if (_playWhenReady) {
                    _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    pauseInternal()
                    invalidateState()
                }
            }
        }
    }

    private val powerLockManager = PowerLockManager(context)
    private val noisyAudioReceiver = NoisyAudioReceiver(context) {
        if (_pauseOnDisconnect) {
            _playWhenReady = false
            pauseInternal()
            invalidateState()
        }
    }

    init {
        ttsEngine.state.onEach { state ->
            when (state) {
                is TtsState.Buffering -> {
                    if (_playbackState != STATE_READY) {
                        _playbackState = STATE_BUFFERING
                    }
                    isEngineSpeaking = false
                    val index = state.utteranceId.toIntOrNull()
                    if (index != null) {
                        if (index != currentParagraphIndex) {
                            currentParagraphIndex = index
                            resumeWordOffset = 0
                            // The paragraph tint moves before this paragraph's first word is
                            // reported. Highlight that word now so the reader never shows only
                            // the paragraph while on-screen text is waiting to be read.
                            currentWordRange = wordRangeAt(index, 0)
                        }
                        queueParagraphsAhead(index)
                    }
                    throttleInvalidateState()
                }
                is TtsState.Speaking -> {
                    _playbackState = STATE_READY
                    isEngineSpeaking = true
                    // Audio is actually flowing now, so the loading indicator can go away.
                    isAwaitingEngineStart = false
                    val index = state.utteranceId.toIntOrNull()
                    if (index != null) {
                        if (index != currentParagraphIndex) {
                            baseWordOffset = 0
                            currentParagraphIndex = index
                            resumeWordOffset = 0
                        }

                        val ttsStart = baseWordOffset + state.start
                        val ttsEnd = baseWordOffset + state.end

                        if (index == currentParagraphIndex && ttsStart < resumeWordOffset && state.frame > 5000) {
                            // Still report that buffering ended even though this stale position is
                            // not allowed to move the word highlight backwards.
                            throttleInvalidateState()
                            return@onEach
                        }

                        val speakable = paragraphs.getOrNull(index)
                        currentWordRange = if (speakable == null) {
                            ttsStart until ttsEnd
                        } else {
                            // Some engines report sub-word ranges (e.g. hyphenated compounds);
                            // expand to the whole word so the entire word is highlighted.
                            val wordRange = speakable.expandToWordRange(ttsStart, ttsEnd)
                            val mapped = if (wordRange.isEmpty()) {
                                speakable.mapTtsRangeToOriginal(ttsStart, ttsEnd)
                            } else {
                                speakable.mapTtsRangeToOriginal(wordRange.first, wordRange.last + 1)
                            }
                            // A state without a usable span (some engines report start == end)
                            // must not drop the highlight: fall back to the word at this position.
                            mapped.takeUnless { it.isEmpty() } ?: wordRangeAt(index, ttsStart)
                        }
                        resumeWordOffset = ttsStart
                        queueParagraphsAhead(index)
                        throttleInvalidateState()
                    }
                }
                is TtsState.Finished -> {
                    isEngineSpeaking = false
                    isAwaitingEngineStart = false
                    // Keep the last word highlighted while the next paragraph is prepared. Clearing
                    // it here would leave only the paragraph tint between utterances.
                    val index = state.utteranceId.toIntOrNull()
                    if (_playWhenReady && _playbackState == STATE_READY && !isPreparing) {
                        // The look-ahead window means the queue is never pre-filled with the whole
                        // article, so "the article ended" is "this was the last paragraph", not
                        // "this was the last request I enqueued".
                        if (index != null && index == paragraphs.lastIndex) {
                            _playbackState = STATE_ENDED
                            _playWhenReady = false
                            releasePlaybackResources()
                            throttleInvalidateState()
                        }
                    }
                }
                is TtsState.Ready -> {
                    isEngineSpeaking = false
                }
                is TtsState.Error -> {
                    Log.e("TtsPlayer", "Engine error: ${state.message}")
                    isEngineSpeaking = false
                    isAwaitingEngineStart = false
                    if (_playWhenReady && _playbackState == STATE_READY && !isPreparing) {
                        val nextIndex = currentParagraphIndex + 1
                        if (nextIndex < paragraphs.size) {
                            currentParagraphIndex = nextIndex
                            resumeWordOffset = 0
                            resumeInternal()
                        } else {
                            _playbackState = STATE_ENDED
                            _playWhenReady = false
                            pauseInternal()
                            releasePlaybackResources()
                        }
                    } else if (_playbackState == STATE_IDLE || _playbackState == STATE_BUFFERING) {
                        _playerError = PlaybackException(state.message, null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                        pauseInternal()
                        _playbackState = STATE_IDLE
                    }
                    throttleInvalidateState()
                }
                is TtsState.Idle -> {
                    // The engine was released (for example the app is shutting down). There is no
                    // pending audio left to wait for, so do not leave the player stuck buffering.
                    isEngineSpeaking = false
                    isAwaitingEngineStart = false
                    throttleInvalidateState()
                }
                else -> {
                    isEngineSpeaking = false
                }
            }
        }.launchIn(scope)

        settingsManager.fastForwardSkipTime.onEach { _seekForwardIncrement = parseSkipTime(it) }.launchIn(scope)
        settingsManager.rewindSkipTime.onEach { _seekBackIncrement = parseSkipTime(it) }.launchIn(scope)
        settingsManager.pauseForInterruptions.onEach { _pauseForInterruptions = it }.launchIn(scope)
        settingsManager.pauseOnDisconnect.onEach { _pauseOnDisconnect = it }.launchIn(scope)
    }

    private fun parseSkipTime(time: String): Long = time.filter { it.isDigit() }.toLongOrNull()?.let { it * 1000L } ?: 15000L

    private var _audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    override fun getState(): State {
        val playlist = playlistItems()

        val currentPositionMs = timeline.positionMs(currentParagraphIndex, resumeWordOffset)

        val currentPlaybackState = if (_playerError != null) {
            STATE_IDLE
        } else if (playlist.isEmpty()) {
            if (isPreparing) STATE_BUFFERING else STATE_IDLE
        } else if (isPreparing || (isAwaitingEngineStart && _playWhenReady)) {
            STATE_BUFFERING
        } else {
            _playbackState
        }

        return State.Builder()
            .setAvailableCommands(availableCommands)
            .setPlayWhenReady(_playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(currentPlaybackState)
            .setPlaybackParameters(_playbackParameters)
            .setPlaybackSuppressionReason(_playbackSuppressionReason)
            .setPlayerError(_playerError)
            .setAudioAttributes(_audioAttributes)
            .setPlaylist(playlist)
            .setPlaylistMetadata(playlist.getOrNull(currentItemIndex)?.mediaMetadata ?: MediaMetadata.EMPTY)
            .setCurrentMediaItemIndex(currentItemIndex)
            .setContentPositionMs(currentPositionMs)
            .setSeekBackIncrementMs(_seekBackIncrement)
            .setSeekForwardIncrementMs(_seekForwardIncrement)
            .build()
    }

    /** The cached playlist of [MediaItemData], rebuilt only when one of its inputs changed. */
    private fun playlistItems(): List<MediaItemData> {
        val snapshot = PlaylistSnapshot(
            mediaRevision = mediaRevision,
            currentItemIndex = currentItemIndex,
            isPreparing = isPreparing,
            totalDurationMs = timeline.totalDurationMs,
            hasParagraphs = paragraphs.isNotEmpty(),
        )
        if (snapshot == cachedPlaylistSnapshot) return cachedPlaylist

        val playlist = buildPlaylistItems()
        cachedPlaylistSnapshot = snapshot
        cachedPlaylist = playlist
        return playlist
    }

    private fun buildPlaylistItems(): List<MediaItemData> {
        if (_currentMediaItem == null && mediaItems.isEmpty() && !isPreparing) return emptyList()

        val itemsToUse = if (mediaItems.isNotEmpty()) mediaItems else listOfNotNull(_currentMediaItem)

        if (itemsToUse.isEmpty() && isPreparing) {
            val dummyItem = MediaItem.Builder()
                .setMediaId("preparing")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(context.getString(R.string.state_loading))
                        .build(),
                )
                .build()
            return listOf(
                MediaItemData.Builder(dummyItem)
                    .setUid(dummyItem.mediaId)
                    .build(),
            )
        }

        return (0 until itemsToUse.size).map { i ->
            val item = itemsToUse[i]
            val durationUs = if (i == currentItemIndex && paragraphs.isNotEmpty()) {
                // Real-time estimate, in the same unit as the reported position. Media3
                // resolves relative seeks by adding milliseconds to that position, so a
                // unit mismatch makes "forward 30 s" jump by paragraphs.
                timeline.totalDurationMs * 1000L
            } else {
                C.TIME_UNSET
            }

            MediaItemData.Builder(item)
                .setUid(item.mediaId)
                .setDurationUs(durationUs)
                .setIsSeekable(true)
                .setMediaMetadata(item.mediaMetadata)
                .build()
        }
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        Log.d("TtsPlayer", "handleSetPlayWhenReady: current=$_playWhenReady, new=$playWhenReady")
        if (_playWhenReady == playWhenReady && _playerError == null) {
            return Futures.immediateVoidFuture()
        }

        _playWhenReady = playWhenReady
        if (playWhenReady) {
            _playerError = null
            if (_playbackState == STATE_IDLE && paragraphs.isNotEmpty()) {
                _playbackState = STATE_READY
            }
            val focusResult = audioFocusManager.requestAudioFocus()
            if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
                resumeInternal()
            } else if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
                _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            } else {
                _playWhenReady = false
                _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            }
        } else {
            pauseInternal()
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        _playerError = null
        if (_playbackState == STATE_IDLE) {
            _playbackState = STATE_BUFFERING
            invalidateState()
            _playbackState = STATE_READY
            invalidateState()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        _playWhenReady = false
        _playbackState = STATE_IDLE
        _playerError = null
        pauseInternal()
        ttsEngine.stop()
        releasePlaybackResources()
        paragraphs = emptyList()
        timeline = PlaybackTimeline(emptyList())
        paragraphLookAhead = lookAheadFor(emptyList())
        currentParagraphIndex = 0
        resumeWordOffset = 0
        baseWordOffset = 0
        currentWordRange = null
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        _playbackParameters = playbackParameters
        ttsEngine.setPlaybackSpeed(playbackParameters.speed)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(items: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        mediaItems.clear()
        mediaItems.addAll(items)
        currentItemIndex = if (items.isEmpty()) 0 else startIndex.coerceIn(0, items.size - 1)
        mediaRevision++
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        // Media3 reports an ignored seek (for example "previous" with no previous item) as
        // INDEX_UNSET/TIME_UNSET together; there is nothing to do rather than skip the article.
        if (mediaItemIndex == C.INDEX_UNSET && positionMs == C.TIME_UNSET) {
            return Futures.immediateVoidFuture()
        }
        if (mediaItemIndex != C.INDEX_UNSET && mediaItemIndex != currentItemIndex) {
            if (mediaItemIndex > currentItemIndex) {
                onSkipNext?.invoke()
            } else {
                onSkipPrevious?.invoke()
            }
            return Futures.immediateVoidFuture()
        }
        // Relative commands are resolved against the position Media3 reports, which is a smoothed
        // extrapolation of ours. Recomputing from the paragraph/word we are actually on keeps a
        // 30 s skip from drifting when the two estimates disagree.
        val targetMs = when (seekCommand) {
            Player.COMMAND_SEEK_FORWARD -> currentEstimatedPositionMs() + _seekForwardIncrement
            Player.COMMAND_SEEK_BACK -> (currentEstimatedPositionMs() - _seekBackIncrement).coerceAtLeast(0L)
            else -> if (positionMs == C.TIME_UNSET) 0L else positionMs
        }
        Log.d(
            "TtsPlayer",
            "handleSeek: command=$seekCommand media3Position=$positionMs " +
                "ourPosition=${currentEstimatedPositionMs()} target=$targetMs",
        )
        seekToPosition(targetMs)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    private fun currentEstimatedPositionMs(): Long = timeline.positionMs(currentParagraphIndex, resumeWordOffset)

    private fun seekToPosition(positionMs: Long) {
        if (paragraphs.isEmpty()) return
        // Paragraph- and word-accurate: the timeline converts the real-time target into a paragraph
        // plus a character offset, and [PlaybackTimeline.locate] snaps that offset to a word start
        // so the engine is never handed half a word ("eading" for "reading").
        val location = timeline.locate(positionMs)
        val pIndex = location.paragraphIndex.coerceIn(0, paragraphs.lastIndex)
        Log.d(
            "TtsPlayer",
            "seekToPosition: target=$positionMs -> paragraph=$pIndex offset=${location.charOffset} " +
                "reported=${timeline.positionMs(pIndex, location.charOffset)}",
        )
        currentParagraphIndex = pIndex
        resumeWordOffset = location.charOffset
        val speakable = paragraphs[pIndex]
        val text = speakable.text
        if (text.isNotEmpty()) {
            val start = location.charOffset.coerceIn(0, text.length - 1)
            var end = start
            while (end < text.length && !text.isHighlightSeparatorAt(end)) {
                end++
            }
            currentWordRange = speakable.mapTtsRangeToOriginal(start, end)
        } else {
            currentWordRange = null
        }
        if (_playWhenReady) {
            resumeInternal()
        }
    }

    fun requestAudioFocus(): Int {
        val result = audioFocusManager.requestAudioFocus()
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_NONE
        } else if (result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            _playbackSuppressionReason = PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        }
        return result
    }

    private fun restoreVolumeAfterDuck() {
        if (isDucking) {
            isDucking = false
            ttsEngine.setVolume(VOLUME_FULL)
        }
    }

    private fun pauseInternal() {
        isAwaitingEngineStart = false
        ttsEngine.stop()
        isEngineSpeaking = false
        noisyAudioReceiver.unregister()
        powerLockManager.releaseLocks()
    }

    private fun resumeInternal() {
        noisyAudioReceiver.register()
        powerLockManager.acquireLocks()
        speakCurrentFrom(currentParagraphIndex, resumeWordOffset)
    }

    fun speak(
        article: Article,
        parsedParagraphs: List<SpeakableText>,
        playWhenReady: Boolean = false,
    ) {
        // Initialize SimpleBasePlayer's cached state while it is still idle. It initializes lazily
        // on the first state access, and the first access otherwise happens after `isPreparing`
        // flips below, which hides the IDLE -> BUFFERING change from PlaybackManager and leaves
        // the UI without its loading indicator on the first play.
        triggerStateInvalidation()
        isPreparing = true
        _playerError = null
        invalidateState()
        try {
            speakInternal(article, parsedParagraphs, playWhenReady)
        } finally {
            // Always clear the preparing flag, even on the empty-article early return or
            // if preparation throws, otherwise playback stays stuck in BUFFERING.
            isPreparing = false
            invalidateState()
        }
    }

    private fun speakInternal(
        article: Article,
        parsedParagraphs: List<SpeakableText>,
        playWhenReady: Boolean,
    ) {
        Log.d("TtsPlayer", "speak() called: title=${article.title}, paragraphs=${parsedParagraphs.size}, playWhenReady=$playWhenReady")
        ttsEngine.stop()
        isEngineSpeaking = false
        isAwaitingEngineStart = false
        paragraphs = parsedParagraphs
        timeline = PlaybackTimeline(parsedParagraphs.map { it.text })
        paragraphLookAhead = lookAheadFor(parsedParagraphs)
        if (paragraphs.isEmpty()) {
            _playbackState = STATE_ENDED
            invalidateState()
            return
        }
        // Prefer the on-disk copy: feed thumbnails and imported EPUB covers are cached locally, and
        // Coil would otherwise re-download an image the device already has.
        val artworkModel = article.artworkModel()
        val artworkUri = article.artworkUri()
        val mediaItem = MediaItem.Builder()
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
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setArtworkUri(artworkUri)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            )
            .build()
        _currentMediaItem = mediaItem
        currentItemIndex = if (!mediaItems.any { it.mediaId == article.id }) {
            mediaItems.clear()
            mediaItems.add(mediaItem)
            0
        } else {
            mediaItems.indexOfFirst { it.mediaId == article.id }
        }
        mediaRevision++
        _playbackState = STATE_READY
        currentParagraphIndex = article.currentParagraphIndex.coerceIn(0, paragraphs.size - 1).takeIf { paragraphs.isNotEmpty() } ?: 0
        val originalOffset = article.currentWordOffset.coerceAtLeast(0)
        val savedOffset = paragraphs.getOrNull(currentParagraphIndex)?.mapOriginalToTts(originalOffset) ?: originalOffset
        if (currentParagraphIndex in paragraphs.indices) {
            val text = paragraphs[currentParagraphIndex].text
            // A persisted offset can land inside a word; snap it so the reported position and the
            // resume point agree with a whole word.
            val ttsStart = if (text.isEmpty()) 0 else snapToWordStart(text, savedOffset)
            resumeWordOffset = ttsStart
            currentWordRange = wordRangeAt(currentParagraphIndex, ttsStart)
        } else {
            resumeWordOffset = savedOffset
            currentWordRange = null
        }
        _playWhenReady = playWhenReady
        if (artworkModel != null) {
            loadArtwork(artworkModel, article.id)
        }
        if (playWhenReady) {
            requestAudioFocus()
            resumeInternal()
        }
        invalidateState()
    }

    private fun loadArtwork(url: String, mediaId: String) {
        scope.launch {
            try {
                val imageLoader = context.imageLoader
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .size(800)
                    .build()
                val result = imageLoader.execute(request)
                if (result is SuccessResult) {
                    // JPEG encoding is CPU-bound; keep it off the main thread.
                    val bytes = withContext(Dispatchers.Default) {
                        val bitmap = result.image.toBitmap()
                        val stream = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 75, stream)
                        stream.toByteArray()
                    }
                    val currentItem = _currentMediaItem
                    if (currentItem != null && currentItem.mediaId == mediaId) {
                        _currentMediaItem = currentItem.buildUpon()
                            .setMediaMetadata(
                                currentItem.mediaMetadata.buildUpon()
                                    .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                                    .build(),
                            )
                            .build()
                        val index = mediaItems.indexOfFirst { it.mediaId == mediaId }
                        if (index != -1) {
                            mediaItems[index] = _currentMediaItem!!
                        }
                        mediaRevision++
                        invalidateState()
                    }
                }
            } catch (e: Exception) {
                Log.e("TtsPlayer", "Error loading artwork", e)
            }
        }
    }

    fun speakAnnouncement(text: String) {
        powerLockManager.acquireLocks()
        if (audioFocusManager.requestAudioFocus() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            ttsEngine.speak(text, "announcement")
        }
    }

    fun releasePlaybackResources() {
        restoreVolumeAfterDuck()
        audioFocusManager.abandonAudioFocus()
        noisyAudioReceiver.unregister()
        powerLockManager.releaseLocks()
    }

    /**
     * Starts playback at [startIndex] from character [wordOffset] and primes the look-ahead window.
     *
     * Only a bounded window of paragraphs is enqueued beyond [startIndex]: every queued paragraph
     * becomes buffered PCM inside the engine, so enqueueing the whole article makes a long article
     * synthesize minutes ahead of playback (CPU pegged, native heap past 1 GB). The window is sized
     * by estimated audio time, not by a fixed count, because a run of headings, list bullets or
     * embedded-post captions is only a second or two long: a two-paragraph window used to drain
     * before the engine had even started the long paragraph after them, which was audible as a
     * multi-second silence. [queueParagraphsAhead] extends the window as playback advances.
     */
    private fun speakCurrentFrom(startIndex: Int, wordOffset: Int = 0) {
        if (startIndex !in paragraphs.indices) return
        val speakable = paragraphs[startIndex]
        // Never resume mid-word: the engine would synthesize the fragment ("eading" for "reading").
        val start = if (speakable.text.isEmpty()) 0 else snapToWordStart(speakable.text, wordOffset)
        baseWordOffset = start
        currentParagraphIndex = startIndex
        resumeWordOffset = start
        // Highlight the word that is about to be spoken while the engine starts, instead of showing
        // only the paragraph tint until the first Speaking state arrives.
        currentWordRange = wordRangeAt(startIndex, start)
        val text = if (start > 0) speakable.text.substring(start) else speakable.text
        isAwaitingEngineStart = true
        ttsEngine.speak(text, startIndex.toString())
        paragraphLookAhead.onSpeak(startIndex)
        queueParagraphsAhead(startIndex)
    }

    /**
     * The original-text range of the whole word at [ttsOffset] in paragraph [paragraphIndex], or
     * null when the paragraph has no text. Used to keep a word highlight visible while the engine
     * has not reported its own word position yet.
     */
    private fun wordRangeAt(paragraphIndex: Int, ttsOffset: Int): IntRange? {
        val speakable = paragraphs.getOrNull(paragraphIndex) ?: return null
        val text = speakable.text
        if (text.isEmpty()) return null
        val start = snapToWordStart(text, ttsOffset)
        var end = start
        while (end < text.length && !text.isHighlightSeparatorAt(end)) end++
        return speakable.mapTtsRangeToOriginal(start, end)
    }

    /** Enqueues the paragraphs that are missing from the look-ahead window anchored at [anchor]. */
    private fun queueParagraphsAhead(anchor: Int) {
        val range = paragraphLookAhead.pendingFrom(anchor)
        if (range.isEmpty()) return
        for (index in range) {
            val speakable = paragraphs.getOrNull(index) ?: continue
            ttsEngine.enqueue(speakable.text, index.toString())
        }
    }

    /** Builds a look-ahead window sized by the estimated spoken duration of [paragraphs]. */
    private fun lookAheadFor(paragraphs: List<SpeakableText>): ParagraphLookAhead = ParagraphLookAhead(
        paragraphDurationsMs = LongArray(paragraphs.size) {
            estimateParagraphDurationMs(paragraphs[it].text)
        },
        lookAheadMs = PARAGRAPH_LOOK_AHEAD_MS,
        maxParagraphs = MAX_QUEUED_PARAGRAPHS,
    )

    fun seekToWord(paragraphIndex: Int, wordRange: IntRange, playWhenReady: Boolean = true) {
        if (paragraphIndex in paragraphs.indices) {
            ttsEngine.stop()
            isAwaitingEngineStart = false
            currentParagraphIndex = paragraphIndex
            currentWordRange = wordRange
            resumeWordOffset = paragraphs[paragraphIndex].mapOriginalToTts(wordRange.first)
            _playWhenReady = playWhenReady
            if (playWhenReady) {
                requestAudioFocus()
                resumeInternal()
            }
            invalidateState()
        }
    }

    fun getParagraphIndex(): Int = currentParagraphIndex
    fun getWordRange(): IntRange? = currentWordRange

    fun triggerStateInvalidation() {
        invalidateState()
    }

    /** Renews the playback wake lock timeout while playback keeps running. */
    fun refreshPowerLocks() {
        powerLockManager.acquireLocks()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): ListenableFuture<*> = Futures.immediateVoidFuture()

    @Deprecated("Deprecated in Player", ReplaceWith("handleSetVolume(volume)"))
    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        ttsEngine.setVolume(volume)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(volume: Int, flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean): ListenableFuture<*> {
        _audioAttributes = audioAttributes
        ttsEngine.setAudioAttributes(audioAttributes.usage, audioAttributes.contentType)
        if (handleAudioFocus && _playWhenReady) {
            requestAudioFocus()
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val VOLUME_FULL = 1.0f
        const val VOLUME_DUCKED = 0.2f

        /**
         * Estimated spoken audio kept queued beyond the paragraph being heard. The window is
         * measured in seconds rather than paragraphs on purpose: articles contain runs of headings,
         * list bullets and one-line captions that are only a second or two long, and a fixed count
         * of them drains before the engine has started the long paragraph after them. That is
         * buffered as a multi-second silence right where the long paragraph begins, most visibly
         * before quoted posts. Audio time also keeps the window small for long paragraphs, where a
         * single paragraph is already minutes of buffered PCM.
         */
        const val PARAGRAPH_LOOK_AHEAD_MS = 30_000L

        /**
         * Hard cap on paragraphs queued ahead, so a run of blank or single-word paragraphs (list
         * markers, images) cannot enqueue an unbounded number of engine requests in one step.
         */
        const val MAX_QUEUED_PARAGRAPHS = 16
    }
}

/**
 * Estimated spoken pace used to map paragraph progress to a real-time position: 400 ms per word is
 * a comfortable ~150 words per minute podcast cadence. An estimate only makes seek targets and the
 * progress bar approximate; it never changes which words are spoken.
 */
internal const val ESTIMATED_MS_PER_WORD = 400L

/** Floor for a paragraph's estimate so an empty paragraph still occupies a seekable slice. */
internal const val MIN_PARAGRAPH_ESTIMATE_MS = 400L

/** Words in [text], counted with the same separators the word highlighter uses. */
internal fun estimateWordCount(text: String): Int {
    var count = 0
    var inWord = false
    for (index in text.indices) {
        val separator = text.isHighlightSeparatorAt(index)
        if (!separator && !inWord) count++
        inWord = !separator
    }
    return count
}

/** Estimated real-time duration of [text] when spoken normally. */
internal fun estimateParagraphDurationMs(text: String): Long = (estimateWordCount(text) * ESTIMATED_MS_PER_WORD).coerceAtLeast(MIN_PARAGRAPH_ESTIMATE_MS)

/**
 * Snaps [charOffset] to the start of a word in [text].
 *
 * Seeking must never hand a half word to the engine: from the middle of "reading" the remainder
 * "eading" is what gets synthesized (and the user hears a truncated word). Uses
 * [isHighlightSeparatorAt] so the boundary matches the highlighter's notion of a word. An offset
 * that already sits on a separator moves forward to the next word; trailing separators fall back to
 * the last word so the result always indexes a real character of a non-empty string.
 */
internal fun snapToWordStart(text: String, charOffset: Int): Int {
    if (text.isEmpty()) return 0
    var index = charOffset.coerceIn(0, text.length)
    if (index == text.length) index = text.length - 1
    if (text.isHighlightSeparatorAt(index)) {
        while (index < text.length && text.isHighlightSeparatorAt(index)) index++
        if (index == text.length) {
            index = charOffset.coerceIn(0, text.length - 1)
        }
    }
    while (index > 0 && !text.isHighlightSeparatorAt(index - 1)) index--
    return index
}

/** A paragraph index plus a word-aligned character offset within that paragraph. */
internal data class TimelineLocation(
    val paragraphIndex: Int,
    val charOffset: Int,
)

/**
 * Maps between paragraph/character progress and an estimated real-time position.
 *
 * Media3 resolves relative seeks (fast forward / rewind) by adding real milliseconds to the position
 * the player reports, and the MediaSession extrapolates that position at the playback speed. Reporting
 * one second per paragraph therefore made "forward 30 s" advance 30 paragraphs and let the reported
 * position run several times faster than the audio. Both duration and position are estimated here in
 * the same unit, so the progress bar, `PlaybackManager` polling and the system session stay
 * consistent with each other.
 */
internal class PlaybackTimeline(private val paragraphTexts: List<String>) {

    private val paragraphDurationsMs = LongArray(paragraphTexts.size) {
        estimateParagraphDurationMs(paragraphTexts[it])
    }

    private val paragraphStartMs = LongArray(paragraphTexts.size)

    init {
        var elapsed = 0L
        for (index in paragraphTexts.indices) {
            paragraphStartMs[index] = elapsed
            elapsed += paragraphDurationsMs[index]
        }
    }

    /** Sum of every paragraph's estimate; 0 when nothing is loaded. */
    val totalDurationMs: Long = if (paragraphDurationsMs.isEmpty()) {
        0L
    } else {
        paragraphStartMs.last() + paragraphDurationsMs.last()
    }

    /** Estimated real-time position of [charOffset] inside paragraph [paragraphIndex]. */
    fun positionMs(paragraphIndex: Int, charOffset: Int): Long {
        if (paragraphIndex !in paragraphTexts.indices) return 0L
        val length = paragraphTexts[paragraphIndex].length
        if (length <= 0) return paragraphStartMs[paragraphIndex]
        val fraction = charOffset.coerceIn(0, length).toDouble() / length
        val within = (paragraphDurationsMs[paragraphIndex] * fraction).toLong()
            .coerceIn(0L, paragraphDurationsMs[paragraphIndex])
        return paragraphStartMs[paragraphIndex] + within
    }

    /** Paragraph and word-aligned character offset at [positionMs], clamped to the article. */
    fun locate(positionMs: Long): TimelineLocation {
        if (paragraphTexts.isEmpty()) return TimelineLocation(paragraphIndex = 0, charOffset = 0)
        val clamped = positionMs.coerceIn(0L, (totalDurationMs - 1).coerceAtLeast(0L))
        // Last paragraph whose start is at or before the target. Paragraph starts increase with the
        // index (every duration has a floor), so this is a binary search rather than a full scan:
        // seeking happened on every skip and the article can hold hundreds of paragraphs.
        var low = 0
        var high = paragraphStartMs.lastIndex
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (paragraphStartMs[mid] <= clamped) {
                low = mid
            } else {
                high = mid - 1
            }
        }
        val index = low
        val duration = paragraphDurationsMs[index]
        val within = clamped - paragraphStartMs[index]
        val length = paragraphTexts[index].length
        val charOffset = if (length == 0 || duration <= 0) {
            0
        } else {
            ((within.toDouble() / duration) * length).toInt()
        }
        return TimelineLocation(index, snapToWordStart(paragraphTexts[index], charOffset))
    }
}

/**
 * Tracks how far the paragraph queue is primed ahead of the paragraph being played.
 *
 * [TtsPlayer] enqueues a bounded window of estimated audio beyond the paragraph currently playing
 * instead of the whole article. The bookkeeping is kept here, free of Android types, so the window
 * can be tested: nothing may be skipped, nothing may be enqueued past the end, and advancing
 * playback must keep the window full.
 *
 * The window is measured in audio time rather than paragraph count because short paragraphs (list
 * markers, headings, captions) drain a count-based window long before the next long paragraph has
 * been synthesized, which playback hears as silence at the start of that paragraph.
 */
internal class ParagraphLookAhead(
    private val paragraphDurationsMs: LongArray,
    private val lookAheadMs: Long,
    private val maxParagraphs: Int,
) {
    /** Highest paragraph index handed to the engine, or -1 when nothing is queued. */
    var lastEnqueuedIndex: Int = -1
        private set

    /** Records that [index] was just passed to `speak`; the window restarts from there. */
    fun onSpeak(index: Int) {
        lastEnqueuedIndex = index
    }

    /**
     * Returns the contiguous indices that still have to be enqueued so that at least [lookAheadMs]
     * of estimated speech is ready beyond [anchor], and marks them as enqueued. Empty when the
     * window already holds enough audio, when the article is exhausted, or when nothing is loaded.
     *
     * At least one paragraph is always queued ahead while the article has one, even if that
     * paragraph alone is longer than the window: otherwise the engine would have nothing to
     * synthesize next while the current paragraph finishes.
     */
    fun pendingFrom(anchor: Int): IntRange {
        if (paragraphDurationsMs.isEmpty()) return IntRange.EMPTY
        val safeAnchor = anchor.coerceIn(0, paragraphDurationsMs.lastIndex)
        // A jump forward (seek forward, engine error recovery) can leave the window behind the
        // anchor; resynchronize instead of replaying paragraphs that already finished.
        if (lastEnqueuedIndex < safeAnchor) lastEnqueuedIndex = safeAnchor

        val first = lastEnqueuedIndex + 1
        if (first > paragraphDurationsMs.lastIndex) return IntRange.EMPTY

        // Audio already queued beyond the anchor. The paragraph being played is not "ahead": its
        // audio is already in the track, so it does not count toward the window.
        var queuedMs = 0L
        for (index in safeAnchor + 1..lastEnqueuedIndex) {
            queuedMs += paragraphDurationsMs[index]
        }
        if (lastEnqueuedIndex > safeAnchor &&
            (queuedMs >= lookAheadMs || lastEnqueuedIndex - safeAnchor >= maxParagraphs)
        ) {
            return IntRange.EMPTY
        }

        var last = lastEnqueuedIndex
        while (last + 1 <= paragraphDurationsMs.lastIndex) {
            val next = last + 1
            if (next - safeAnchor > maxParagraphs) break
            last = next
            queuedMs += paragraphDurationsMs[next]
            if (queuedMs >= lookAheadMs) break
        }
        if (last == lastEnqueuedIndex) return IntRange.EMPTY
        val range = first..last
        lastEnqueuedIndex = last
        return range
    }
}
