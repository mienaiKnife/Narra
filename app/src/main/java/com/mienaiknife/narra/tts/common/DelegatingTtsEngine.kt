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
package com.mienaiknife.narra.tts.common

import com.mienaiknife.narra.domain.TtsEngine
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.repository.ModelRepository
import com.mienaiknife.narra.playback.PlaybackSettingsManager
import com.mienaiknife.narra.tts.android.AndroidTtsEngine
import com.mienaiknife.narra.tts.ondevice.SherpaTtsEngine
import dagger.Lazy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DelegatingTtsEngine
@Inject
constructor(
    private val androidTtsEngine: Lazy<AndroidTtsEngine>,
    private val sherpaTtsEngine: Lazy<SherpaTtsEngine>,
    private val settingsManager: PlaybackSettingsManager,
    private val modelRepository: ModelRepository,
) : TtsEngine {
    /**
     * Delegates over already-created engines. Only for tests: the injected constructor takes [Lazy]
     * engines so neither one is built until it is actually selected.
     */
    internal constructor(
        androidEngine: AndroidTtsEngine,
        sherpaEngine: SherpaTtsEngine,
        settingsManager: PlaybackSettingsManager,
        modelRepository: ModelRepository,
    ) : this(
        androidTtsEngine = Lazy<AndroidTtsEngine> { androidEngine },
        sherpaTtsEngine = Lazy<SherpaTtsEngine> { sherpaEngine },
        settingsManager = settingsManager,
        modelRepository = modelRepository,
    )

    private val _state = MutableStateFlow<TtsState>(TtsState.Idle)
    override val state: StateFlow<TtsState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var engineStateJob: Job? = null

    /**
     * Engines that have actually been constructed. [release] only tears these down: resolving an
     * engine there would construct it just to free it, and constructing the on-device engine loads
     * a 50-350 MB ONNX model and indexes the lexicon.
     */
    private var androidInstance: AndroidTtsEngine? = null
    private var sherpaInstance: SherpaTtsEngine? = null

    /** Engine currently receiving calls, `null` until one is resolved. */
    private var currentEngine: TtsEngine? = null

    private var currentSpeed = 1.0f
    private var currentVolume = 1.0f
    private var currentAudioUsage = android.media.AudioAttributes.USAGE_MEDIA
    private var currentAudioContentType = android.media.AudioAttributes.CONTENT_TYPE_SPEECH

    init {
        scope.launch {
            settingsManager.ttsEngine.collectLatest { engineType ->
                switchEngine(engineType)
            }
        }

        // Auto-select Sherpa voice when only one is available
        scope.launch {
            combine(
                settingsManager.ttsEngine,
                settingsManager.ttsModelId,
                modelRepository.getAvailableModels(),
            ) { engine, modelId, models ->
                Triple(engine, modelId, models)
            }.collect { (engine, modelId, models) ->
                if (engine == "ondevice") {
                    val downloadedModels = models.filter { it.isDownloaded }
                    val currentModelIsDownloaded = downloadedModels.any { it.id == modelId }

                    if (!currentModelIsDownloaded && downloadedModels.size == 1) {
                        settingsManager.setTtsModelId(downloadedModels[0].id)
                    }
                }
            }
        }
    }

    private fun switchEngine(engineType: String) {
        // `Lazy.get()` returns the singleton that was already resolved when the type did not
        // change, so resolving here never constructs the other engine; only a real change swaps
        // the delegate.
        val newEngine: TtsEngine = when (engineType) {
            "android" -> resolveAndroid()
            "ondevice" -> resolveSherpa()
            else -> return
        }
        if (currentEngine === newEngine && engineStateJob != null) return

        // Stop the outgoing engine but do not release the Sherpa singleton: releasing it cancels
        // its jobs and leaves the shared initialization flows unable to re-emit, so switching
        // back to on-device would silently stop producing audio.
        currentEngine?.stop()
        currentEngine = newEngine

        // Apply current settings to the new engine
        applySettings(newEngine)

        engineStateJob?.cancel()
        engineStateJob =
            scope.launch {
                newEngine.state.collect {
                    _state.value = it
                }
            }
    }

    private fun applySettings(engine: TtsEngine) {
        engine.setPlaybackSpeed(currentSpeed)
        engine.setVolume(currentVolume)
        engine.setAudioAttributes(currentAudioUsage, currentAudioContentType)
    }

    private fun resolveAndroid(): AndroidTtsEngine {
        val resolved = androidInstance ?: androidTtsEngine.get()
        androidInstance = resolved
        return resolved
    }

    private fun resolveSherpa(): SherpaTtsEngine {
        val resolved = sherpaInstance ?: sherpaTtsEngine.get()
        sherpaInstance = resolved
        return resolved
    }

    /**
     * Engine for calls that need one before the settings flow has emitted. It resolves the Android
     * engine, which is what the previous eager `currentEngine = androidTtsEngine` default used, and
     * applies the settings stored so far so an early `speak` sounds like it did before.
     */
    private fun delegate(): TtsEngine {
        currentEngine?.let { return it }
        val engine = resolveAndroid()
        applySettings(engine)
        currentEngine = engine
        return engine
    }

    override fun speak(
        text: String,
        utteranceId: String,
    ) {
        delegate().speak(text, utteranceId)
    }

    override fun enqueue(
        text: String,
        utteranceId: String,
    ) {
        delegate().enqueue(text, utteranceId)
    }

    override fun stop() {
        // Nothing is playing until an engine is resolved, and `switchEngine` stops the outgoing
        // engine on a real switch, so this never needs to construct one.
        currentEngine?.stop()
    }

    override fun setPlaybackSpeed(speed: Float) {
        currentSpeed = speed
        // `switchEngine` applies the stored value to the selected engine.
        currentEngine?.setPlaybackSpeed(speed)
    }

    override fun setAudioAttributes(
        usage: Int,
        contentType: Int,
    ) {
        currentAudioUsage = usage
        currentAudioContentType = contentType
        currentEngine?.setAudioAttributes(usage, contentType)
    }

    override fun setVolume(volume: Float) {
        currentVolume = volume
        currentEngine?.setVolume(volume)
    }

    override fun release() {
        // Only engines that were actually created are released; the injected ones are lazy so an
        // engine the user never selected was never constructed.
        androidInstance?.release()
        sherpaInstance?.release()
    }
}
