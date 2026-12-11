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
package com.mienaiknife.narra.tts.ondevice

import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import com.k2fsa.sherpa.onnx.*
import com.mienaiknife.narra.data.repositories.ModelLexicons
import com.mienaiknife.narra.domain.TtsEngine
import com.mienaiknife.narra.domain.TtsErrorReason
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.CustomPronunciation
import com.mienaiknife.narra.domain.models.SherpaVoiceDefaults
import com.mienaiknife.narra.domain.models.SherpaVoiceOverrides
import com.mienaiknife.narra.domain.models.SherpaVoiceParams
import com.mienaiknife.narra.domain.models.TtsModel
import com.mienaiknife.narra.domain.models.TtsModelType
import com.mienaiknife.narra.domain.models.defaultVoiceParams
import com.mienaiknife.narra.domain.models.isHighlightSeparatorAt
import com.mienaiknife.narra.domain.models.renderKeyFor
import com.mienaiknife.narra.domain.repository.CustomPronunciationRepository
import com.mienaiknife.narra.domain.repository.ModelRepository
import com.mienaiknife.narra.playback.PlaybackSettingsManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

@Singleton
class SherpaTtsEngine @Inject constructor(
    private val modelRepository: ModelRepository,
    private val settingsManager: PlaybackSettingsManager,
    private val customPronunciationRepository: CustomPronunciationRepository,
    // Only read to decide whether the native library logs its lexicon decisions; the context is
    // not retained. Nullable only because the unit tests construct the engine without one.
    @ApplicationContext appContext: Context? = null,
) : TtsEngine {

    /**
     * Whether Sherpa-ONNX's native debug logging is on. It prints `Lexicon matched` /
     * `OOV word skipped` per token, which is the documented way to diagnose a dropped word
     * (`adb logcat | grep -E "Lexicon matched|OOV word skipped"`, docs/TTS_ENGINES.md), but it
     * costs log volume and CPU on every sentence of every article. Following the installed build
     * keeps that diagnosis path in debug builds and leaves release builds quiet.
     */
    private val nativeDebugLogging: Boolean =
        appContext?.applicationInfo?.let { info ->
            (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        } ?: false

    private val _state = MutableStateFlow<TtsState>(TtsState.Initializing)
    override val state: StateFlow<TtsState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var tts: OfflineTts? = null

    /**
     * Serializes native calls on [tts] with its teardown. Releasing the engine while
     * `generateWithConfigAndCallback` is running aborts the process inside ONNX Runtime, so a
     * reload waits here for the in-flight sentence to return. The session id changes first, so the
     * generation callback stops at the next chunk instead of running the sentence to completion.
     */
    private val nativeEngineLock = Any()

    /**
     * Words the engine's lexicon can pronounce. Built on the IO dispatcher during initialization
     * and read by the synthesis loop, so it is volatile; `null` means "do not rewrite unknown
     * words" (no model, a frontend without a lexicon, or a failed index build).
     */
    @Volatile
    private var lexiconIndex: LexiconIndex? = null

    /**
     * Builds pre-phonemized input for sentences the lexicon cannot pronounce. `null` when the
     * selected model has no `phoneme_codepoints` path, when the lexicon is missing, or when the
     * phoneme data could not be loaded; in that case the engine keeps the text/spelling path.
     */
    @Volatile
    private var phonemePlanner: PhonemePlanner? = null

    /**
     * Exact word timings from Sherpa-ONNX's forced aligner. Opened lazily once the language's
     * alignment package has been downloaded; `null` while it is missing, loading, or unsupported,
     * in which case [estimateWordBoundaries] provides the timings.
     */
    @Volatile
    private var forcedAligner: SherpaForcedAligner? = null

    /** Serializes forced-aligner use with the download that opens and the teardown that frees it. */
    private val forcedAlignerLock = Any()

    /** Background download/open of [forcedAligner]; cancelled when the language changes. */
    private var forcedAlignerJob: Job? = null

    /** Language [forcedAligner] belongs to, or the one currently being downloaded. */
    @Volatile
    private var forcedAlignerLanguage: String? = null

    /**
     * Wall-clock time before which a failed aligner download is not retried. Playback is the only
     * trigger for the download, so without it an offline session would retry on every sentence.
     */
    @Volatile
    private var forcedAlignerRetryAt: Long = 0L

    /** Language of the loaded voice; the aligner is language-scoped like the lexicon. */
    @Volatile
    private var currentLanguage: String? = null

    private var audioTrack: AudioTrack? = null
    private var playbackSpeed = 1.0f
    private var volume = 1.0f
    private var audioUsage = AudioAttributes.USAGE_MEDIA
    private var audioContentType = AudioAttributes.CONTENT_TYPE_SPEECH

    /**
     * Requests waiting for the synthesis loop. Deliberately small: every request becomes seconds of
     * buffered PCM, so a bounded queue turns a stalled consumer (for example a full `AudioTrack`
     * buffer) into backpressure instead of unbounded memory growth. [TtsPlayer] also keeps only a
     * couple of paragraphs queued ahead of playback.
     */
    private val utteranceQueue = Channel<UtteranceRequest>(UTTERANCE_QUEUE_CAPACITY)

    /**
     * Hand-off queue for the non-suspending [enqueue]. It only holds small request objects (the text
     * is already owned by the caller), and a single [requestForwarderJob] moves entries into
     * [utteranceQueue] with a suspending send. That keeps both order and backpressure without ever
     * blocking the caller, which is the main thread.
     */
    private val pendingRequests = Channel<UtteranceRequest>(Channel.UNLIMITED)

    /**
     * Streams synthesized but not yet played. Two means "one being played, one waiting": enough for
     * the next paragraph to be ready while the current one plays, without letting synthesis race an
     * entire article ahead of the speaker.
     */
    private val synthesizedQueue = Channel<SynthesizedAudioStream>(SYNTHESIZED_QUEUE_CAPACITY)

    private var requestForwarderJob: Job? = null
    private var synthesisJob: Job? = null
    private var playbackJob: Job? = null
    private var monitorJob: Job? = null
    private var currentModelId: String? = null

    /**
     * Voice chosen in settings, set as soon as the settings flow is collected. Unlike
     * [currentModelId] it is non-null while that voice's native engine is still loading, which is
     * what tells [isAvailableForRequests] that a request should wait rather than report a missing
     * voice.
     */
    @Volatile
    private var selectedModelId: String? = null
    private var lastSettingsSignature: Triple<String?, SherpaVoiceParams, List<CustomPronunciation>>? = null

    /** Native-config values this app applies to the current model; unsupported ones are cleared. */
    @Volatile
    private var currentPauseScale: Float = SherpaVoiceDefaults.PAUSE_SCALE

    /** Narra-level silence inserted between per-sentence synthesis calls. */
    @Volatile
    private var extraPauseMs: Int = SherpaVoiceDefaults.EXTRA_PAUSE_MS

    @Volatile
    private var currentSpeakerCount: Int = 1

    private val currentSessionId = AtomicInteger(0)
    private var currentSampleRate: Int = -1

    /**
     * Frames queued to the current [AudioTrack] since it was created. Writes are non-blocking and
     * run ahead of playback, so a stream starts at this position, not at the playback head observed
     * when its first sample is written.
     */
    private var framesWrittenToTrack: Long = 0

    private val activeStreams = java.util.Collections.synchronizedList(mutableListOf<StreamPlaybackInfo>())

    /**
     * Wakes [monitorJob] out of its idle wait when a stream starts. Conflated because the signal is
     * only a hint to re-check [activeStreams]; a wake-up that arrives while the monitor is already
     * polling does not need to be queued twice.
     */
    private val playbackSignal = Channel<Unit>(Channel.CONFLATED)

    internal data class StreamPlaybackInfo(
        val stream: SynthesizedAudioStream,
        var startFrame: Long = -1,
        var totalFrames: Int,
        var isWriteFinished: Boolean = false,
        val boundaries: MutableList<WordBoundary> = mutableListOf(),
    )

    /**
     * Everything that can change the native engine or the synthesis loop. Native-config changes
     * re-initialize it; the pronunciation list is included because the patched lexicon is rebuilt
     * and reloaded during initialization.
     */
    private data class EngineSettings(
        val modelId: String?,
        val modelType: TtsModelType?,
        val params: SherpaVoiceParams,
        val pronunciations: List<CustomPronunciation>,
    )

    data class UtteranceRequest(val text: String, val utteranceId: String, val sessionId: Int)

    data class WordBoundary(
        val startChar: Int,
        val endChar: Int,
        val startSample: Int,
        val endSample: Int,
    )

    sealed class AudioStreamEvent {
        data class Chunk(val samples: FloatArray) : AudioStreamEvent() {
            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (javaClass != other?.javaClass) return false
                other as Chunk
                return samples.contentEquals(other.samples)
            }

            override fun hashCode(): Int = samples.contentHashCode()
        }

        /**
         * Word boundaries for one synthesized sentence, in stream frames and character offsets.
         * Sent before that sentence's audio so highlighting is ready as soon as it starts playing.
         */
        data class Boundaries(val boundaries: List<WordBoundary>) : AudioStreamEvent()
        object Finished : AudioStreamEvent()
    }

    internal data class SynthesizedAudioStream(
        val eventChannel: Channel<AudioStreamEvent>,
        val sampleRate: Int,
        val utteranceId: String,
        val sessionId: Int,
    )

    private var currentSpeakerId: Int? = null

    init {
        scope.launch {
            settingsManager.migrateLegacyVoiceSettings()
            combine(
                settingsManager.ttsModelId,
                modelRepository.getAvailableModels(),
                settingsManager.sherpaVoiceOverrides,
                customPronunciationRepository.observeAll(),
            ) { modelId, models, overrides, pronunciations ->
                val modelType = models.find { it.id == modelId }?.type
                val defaults = modelType?.defaultVoiceParams() ?: SherpaVoiceParams()
                val modelOverrides = modelId?.let { overrides[it] } ?: SherpaVoiceOverrides()
                EngineSettings(
                    modelId = modelId,
                    modelType = modelType,
                    params = modelOverrides.applyTo(defaults),
                    pronunciations = pronunciations,
                )
            }
                .distinctUntilChanged()
                .collectLatest { settings -> applySettings(settings) }
        }
    }

    private suspend fun applySettings(settings: EngineSettings) {
        // These take effect without rebuilding the model.
        extraPauseMs = settings.params.extraPauseMs
        currentSpeakerId = settings.params.speakerId
        selectedModelId = settings.modelId

        val renderKey = settings.params.renderKeyFor(settings.modelType)
        val signature = Triple(settings.modelId, renderKey, settings.pronunciations)
        val needsInitialization = signature != lastSettingsSignature ||
            (tts == null && settings.modelId != null)
        if (!needsInitialization) return

        // Debounce slider drags; a model switch should happen immediately.
        if (settings.modelId == currentModelId && tts != null) {
            delay(500.milliseconds)
        }
        lastSettingsSignature = signature
        initializeEngine(settings, renderKey)
    }

    private suspend fun initializeEngine(
        settings: EngineSettings,
        renderKey: SherpaVoiceParams,
    ) {
        withContext(Dispatchers.IO) {
            _state.value = TtsState.Initializing
            try {
                // Invalidate in-flight work first: the generation callback sees the new session
                // and returns 0, so the native call we wait for below stops quickly.
                currentSessionId.incrementAndGet()

                // Stop any current synthesis/playback loops
                requestForwarderJob?.cancel()
                synthesisJob?.cancel()
                playbackJob?.cancel()

                drainQueues()

                // Wait for any in-flight native synthesis call before freeing the old engine.
                synchronized(nativeEngineLock) {
                    tts?.release()
                    tts = null
                    lexiconIndex = null
                    phonemePlanner = null
                }
                synchronized(this@SherpaTtsEngine) {
                    currentSampleRate = -1
                }

                if (settings.modelId == null) {
                    Log.d("SherpaTtsEngine", "Engine skipped initialization: no model selected")
                    currentModelId = null
                    currentLanguage = null
                    releaseForcedAligner()
                    currentSpeakerCount = 1
                    currentPauseScale = renderKey.pauseScale
                    _state.value = TtsState.Idle
                    return@withContext
                }

                val models = modelRepository.getAvailableModels().first()
                val modelMetadata = models.find { it.id == settings.modelId }
                val modelPath = modelRepository.getModelPath(settings.modelId)

                if (modelPath == null || modelMetadata == null) {
                    _state.value = TtsState.Error("Model files not found")
                    return@withContext
                }

                // Sherpa-ONNX aborts the process (SIGABRT) when a configured model file is missing,
                // which the try/catch below cannot intercept. Check first so a broken install
                // reports an error the UI can show instead of killing the app.
                val missingFiles = missingModelFiles(File(modelPath), modelMetadata.type)
                if (missingFiles.isNotEmpty()) {
                    Log.e(
                        "SherpaTtsEngine",
                        "Model ${settings.modelId} is missing required files: " +
                            missingFiles.joinToString(),
                    )
                    _state.value = TtsState.Error(
                        "This voice is missing files it needs (${missingFiles.joinToString()}). " +
                            "Delete it and download it again.",
                    )
                    return@withContext
                }

                // The forced aligner is language-scoped, so a voice change within the same language
                // keeps it. Anything else drops the native model and any download in flight; the
                // new one is opened on first playback, after its package is downloaded.
                currentLanguage = modelMetadata.language
                if (forcedAlignerLanguage != modelMetadata.language) {
                    releaseForcedAligner()
                }

                val lexiconPath = if (requiresLexicon(modelMetadata.type)) {
                    val path = modelRepository.ensureLexiconAvailable(modelMetadata.language) ?: run {
                        Log.e(
                            "SherpaTtsEngine",
                            "No lexicon available for language '${modelMetadata.language}'",
                        )
                        _state.value = TtsState.Error(
                            "No pronunciation lexicon available for language " +
                                "'${modelMetadata.language}'. Sherpa-ONNX 2.x cannot synthesize " +
                                "this model without one.",
                        )
                        return@withContext
                    }
                    // Index the words before publishing `tts`: the synthesis loop uses this to
                    // rewrite out-of-vocabulary words the native frontend would silently drop.
                    val index = loadLexiconIndex(path)
                    lexiconIndex = index
                    phonemePlanner = loadPhonemePlanner(modelMetadata, modelPath, path, index)
                    path
                } else {
                    lexiconIndex = null
                    phonemePlanner = null
                    ""
                }

                val modelConfig = createModelConfig(modelMetadata, modelPath, lexiconPath, renderKey)
                val config = OfflineTtsConfig(
                    model = modelConfig,
                    ruleFsts = "",
                    ruleFars = "",
                    maxNumSentences = 1,
                    silenceScale = renderKey.pauseScale,
                )

                val newTts = OfflineTts(null, config)
                val speakerCount = newTts.numSpeakers().coerceAtLeast(1)
                synchronized(nativeEngineLock) {
                    tts = newTts
                }
                currentSpeakerCount = speakerCount
                currentModelId = settings.modelId
                currentPauseScale = renderKey.pauseScale
                Log.i(
                    "SherpaTtsEngine",
                    "Engine initialized successfully with model: ${settings.modelId}, " +
                        "type: ${modelMetadata.type}",
                )
                _state.value = TtsState.Ready
                startLoops()
            } catch (e: Exception) {
                Log.e("SherpaTtsEngine", "Failed to initialize engine", e)
                _state.value = TtsState.Error(e.message ?: "Unknown initialization error")
            }
        }
    }

    /**
     * Builds the lexicon index used to rewrite out-of-vocabulary words. It runs on the IO
     * dispatcher and a failure is not fatal: without an index, synthesis still works and unknown
     * words are skipped exactly as before. [LexiconIndex] caches the last index it built, so a
     * reload that reuses the same lexicon file does not read and hash it again.
     */
    private fun loadLexiconIndex(lexiconPath: String): LexiconIndex? = try {
        LexiconIndex.load(File(lexiconPath))
    } catch (e: Exception) {
        Log.e("SherpaTtsEngine", "Could not index the pronunciation lexicon: $lexiconPath", e)
        null
    }

    /**
     * Builds the optional pre-phonemized path. A failure here is not fatal: the engine keeps the
     * text/spelling path, which is the same behavior as before this feature.
     */
    private fun loadPhonemePlanner(
        model: TtsModel,
        modelPath: String,
        lexiconPath: String,
        index: LexiconIndex?,
    ): PhonemePlanner? {
        if (index == null || !supportsPhonemeInput(model.type)) return null
        if (!hasPronunciationFallback(model.language)) return null
        return try {
            val pronunciations = LexiconPronunciations.load(File(lexiconPath), index.singleWordHashes())
            val inventory = ModelPhoneInventory.load(File(modelPath, "tokens.txt")) ?: return null
            PhonemePlanner(
                index = index,
                pronunciations = pronunciations,
                g2p = EnglishLtsGraphemeToPhoneme(),
                inventory = inventory,
            )
        } catch (e: Exception) {
            Log.e("SherpaTtsEngine", "Could not prepare the phoneme fallback", e)
            null
        }
    }

    internal fun createModelConfig(
        model: TtsModel,
        modelPath: String,
        lexiconPath: String,
        params: SherpaVoiceParams,
    ): OfflineTtsModelConfig {
        var vits = OfflineTtsVitsModelConfig()
        var matcha = OfflineTtsMatchaModelConfig()
        var kokoro = OfflineTtsKokoroModelConfig()
        var zipvoice = OfflineTtsZipVoiceModelConfig()
        var kitten = OfflineTtsKittenModelConfig()
        var pocket = OfflineTtsPocketModelConfig()
        var supertonic = OfflineTtsSupertonicModelConfig()

        when (model.type) {
            TtsModelType.VITS -> {
                vits = OfflineTtsVitsModelConfig(
                    model = File(modelPath, "model.onnx").absolutePath,
                    lexicon = lexiconPath,
                    tokens = File(modelPath, "tokens.txt").absolutePath,
                    noiseScale = params.noiseScale,
                    noiseScaleW = params.noiseScaleW,
                    lengthScale = params.lengthScale,
                )
            }

            TtsModelType.MATCHA -> {
                matcha = OfflineTtsMatchaModelConfig(
                    acousticModel = File(modelPath, "model.onnx").absolutePath,
                    vocoder = File(modelPath, "vocoder.onnx").absolutePath,
                    lexicon = lexiconPath,
                    tokens = File(modelPath, "tokens.txt").absolutePath,
                    noiseScale = params.noiseScale,
                    lengthScale = params.lengthScale,
                )
            }

            TtsModelType.KOKORO -> {
                kokoro = OfflineTtsKokoroModelConfig(
                    model = File(modelPath, "model.onnx").absolutePath,
                    voices = File(modelPath, "voices.bin").absolutePath,
                    tokens = File(modelPath, "tokens.txt").absolutePath,
                    lexicon = lexiconPath,
                    lengthScale = params.lengthScale,
                )
            }

            TtsModelType.ZIPVOICE -> {
                zipvoice = OfflineTtsZipVoiceModelConfig(
                    encoder = File(modelPath, "encoder.onnx").absolutePath,
                    decoder = File(modelPath, "decoder.onnx").absolutePath,
                    tokens = File(modelPath, "tokens.txt").absolutePath,
                    lexicon = lexiconPath,
                )
            }
            TtsModelType.KITTEN -> {
                kitten = OfflineTtsKittenModelConfig(
                    model = File(modelPath, "model.onnx").absolutePath,
                    voices = File(modelPath, "voices.bin").absolutePath,
                    tokens = File(modelPath, "tokens.txt").absolutePath,
                    lengthScale = params.lengthScale,
                    lexicon = lexiconPath,
                )
            }
            TtsModelType.POCKET -> {
                pocket = OfflineTtsPocketModelConfig(
                    lmFlow = File(modelPath, "lm_flow.onnx").absolutePath,
                    lmMain = File(modelPath, "lm_main.onnx").absolutePath,
                    encoder = File(modelPath, "encoder.onnx").absolutePath,
                    decoder = File(modelPath, "decoder.onnx").absolutePath,
                    textConditioner = File(modelPath, "text_conditioner.onnx").absolutePath,
                    vocabJson = File(modelPath, "vocab.json").absolutePath,
                    tokenScoresJson = File(modelPath, "token_scores.json").absolutePath,
                )
            }
            TtsModelType.SUPERTONIC -> {
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = File(modelPath, "duration_predictor.onnx").absolutePath,
                    textEncoder = File(modelPath, "text_encoder.onnx").absolutePath,
                    vectorEstimator = File(modelPath, "vector_estimator.onnx").absolutePath,
                    vocoder = File(modelPath, "vocoder.onnx").absolutePath,
                    ttsJson = File(modelPath, "tts.json").absolutePath,
                    unicodeIndexer = File(modelPath, "unicode_indexer.onnx").absolutePath,
                    voiceStyle = File(modelPath, "voice_style.bin").absolutePath,
                )
            }
        }

        return OfflineTtsModelConfig(
            vits = vits,
            matcha = matcha,
            kokoro = kokoro,
            zipvoice = zipvoice,
            kitten = kitten,
            pocket = pocket,
            supertonic = supertonic,
            numThreads = params.cpuThreads,
            debug = nativeDebugLogging,
            provider = "cpu",
        )
    }

    /**
     * Asks the forced aligner for exact word timings for one synthesized sentence.
     *
     * Returns `null` while the language's alignment package is still being downloaded or cannot be
     * opened (the download starts here, on the first sentence actually played, so browsing a voice
     * list never fetches ~47 MB), and when the aligner cannot match this utterance. The caller then
     * keeps the character-weight estimate.
     */
    private fun alignSentence(
        samples: FloatArray,
        sampleRate: Int,
        text: String,
    ): List<AlignedWord>? {
        val language = currentLanguage ?: return null
        if (synchronized(forcedAlignerLock) { forcedAligner } == null) {
            requestForcedAligner(language)
            return null
        }
        // The aligner may have been released between the check above and this call; `align` reports
        // that as `null` rather than throwing, so playback keeps its estimate.
        return synchronized(forcedAlignerLock) { forcedAligner?.align(samples, sampleRate, text) }
    }

    /** Starts the one-time download/open for [language] unless one already ran or is in flight. */
    private fun requestForcedAligner(language: String) {
        if (forcedAlignerLanguage == language) return
        if (System.currentTimeMillis() < forcedAlignerRetryAt) return
        // Claim the language first so a second sentence does not launch a parallel download.
        forcedAlignerLanguage = language
        forcedAlignerJob = scope.launch(Dispatchers.IO) {
            val directory = try {
                modelRepository.ensureForcedAlignerAvailable(language)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SherpaTtsEngine", "Could not download the forced aligner for '$language'", e)
                null
            }

            if (directory == null) {
                // Unsupported language, or a failed download: allow a later attempt, but not one
                // per sentence while offline.
                forcedAlignerLanguage = null
                forcedAlignerRetryAt = System.currentTimeMillis() + ALIGNER_RETRY_DELAY_MS
                return@launch
            }

            val opened = SherpaForcedAligner.open(File(directory), language)
            synchronized(forcedAlignerLock) {
                if (opened != null && currentLanguage == language) {
                    forcedAligner?.release()
                    forcedAligner = opened
                    Log.i("SherpaTtsEngine", "Forced aligner ready for '$language': $directory")
                } else {
                    opened?.release()
                    if (opened == null) {
                        forcedAlignerLanguage = null
                        forcedAlignerRetryAt = System.currentTimeMillis() + ALIGNER_RETRY_DELAY_MS
                    }
                }
            }
        }
    }

    /** Stops any aligner download and frees the native model. */
    private fun releaseForcedAligner() {
        forcedAlignerJob?.cancel()
        forcedAlignerJob = null
        synchronized(forcedAlignerLock) {
            forcedAligner?.release()
            forcedAligner = null
        }
        forcedAlignerLanguage = null
        forcedAlignerRetryAt = 0L
    }

    private fun startLoops() {
        requestForwarderJob?.cancel()
        synthesisJob?.cancel()
        playbackJob?.cancel()
        monitorJob?.cancel()

        // The only coroutine that touches `utteranceQueue` from the enqueue side. `enqueue` is not
        // suspending, so it cannot apply backpressure itself; a single forwarder preserves the order
        // of `speak`/`enqueue` calls and suspends here when the bounded queue is full.
        requestForwarderJob = scope.launch(Dispatchers.Default) {
            for (request in pendingRequests) {
                if (request.sessionId != currentSessionId.get()) continue
                utteranceQueue.send(request)
            }
        }

        synthesisJob = scope.launch(Dispatchers.Default) {
            for (request in utteranceQueue) {
                if (request.sessionId != currentSessionId.get()) continue
                val eventChannel = Channel<AudioStreamEvent>(EVENT_CHANNEL_CAPACITY)
                try {
                    // Normalize once, then work one sentence at a time. A sentence that needs the
                    // letter-to-sound fallback goes through `phoneme_codepoints`; every other
                    // sentence keeps the native lexicon path (and its current prosody).
                    val normalized = SpeechTextNormalizer.normalize(request.text)

                    val sampleRate = synchronized(nativeEngineLock) {
                        if (request.sessionId != currentSessionId.get()) null else tts?.sampleRate()
                    }
                    if (sampleRate == null) continue

                    // Publish the stream even when the text has nothing to say: the player needs the
                    // matching `Finished` event to advance past a blank paragraph.
                    synthesizedQueue.send(
                        SynthesizedAudioStream(
                            eventChannel,
                            sampleRate,
                            request.utteranceId,
                            request.sessionId,
                        ),
                    )

                    if (normalized.text.isBlank()) {
                        eventChannel.send(AudioStreamEvent.Finished)
                        continue
                    }

                    val audioChunkFrames = (sampleRate * AUDIO_CHUNK_SECONDS).coerceAtLeast(1)

                    // `speed` must stay 1.0: for VITS/Matcha it overrides lengthScale, and the
                    // player already applies user speed by time-stretching the output.
                    val genConfig = GenerationConfig(
                        speed = 1.0f,
                        sid = (currentSpeakerId ?: 0).coerceIn(0, currentSpeakerCount - 1),
                        silenceScale = currentPauseScale,
                    )

                    var framesGenerated = 0
                    val planner = phonemePlanner
                    val sentences = splitIntoSentences(normalized.text)
                    for ((sentenceIndex, sentence) in sentences.withIndex()) {
                        if (request.sessionId != currentSessionId.get()) break
                        val sentenceSpeech = normalized.slice(sentence)
                        if (sentenceSpeech.text.none { it.isLetterOrDigit() }) continue

                        // A non-null plan means at least one word needed pre-phonemized input
                        // (G2P, a generated plural/possessive suffix, or spelling). Its phones are
                        // for the whole sentence, so the text argument must be empty. A planner
                        // failure must not break playback: fall back to the text path.
                        val phonemePlan = try {
                            planner?.plan(sentenceSpeech.text)
                        } catch (e: Exception) {
                            Log.e("SherpaTtsEngine", "Phoneme planning failed; using text", e)
                            null
                        }
                        var boundarySpeech = sentenceSpeech
                        var sentenceText = sentenceSpeech.text
                        var generationText = sentenceText
                        var generationConfig = genConfig
                        if (phonemePlan != null) {
                            if (nativeDebugLogging) {
                                Log.d("SherpaTtsEngine", "Phoneme fallback: ${sentenceSpeech.text.take(80)}")
                            }
                            generationText = ""
                            generationConfig = genConfig.copy(phonemeCodepoints = arrayOf(phonemePlan))
                        } else {
                            val rewritten = SpeechTextPreparer.prepareNormalized(sentenceSpeech, lexiconIndex)
                            boundarySpeech = rewritten
                            sentenceText = rewritten.text
                            generationText = sentenceText
                        }

                        // One `generate` call per sentence segment. Sherpa's frontend already runs
                        // sentence by sentence (`maxNumSentences = 1`), so this does not change the
                        // audio, but it gives the forced aligner one exact audio span and transcript
                        // per sentence instead of one long paragraph to align.
                        val chunks = mutableListOf<FloatArray>()
                        var sentenceFrames = 0
                        val callback = object : SherpaTtsCallback() {
                            override fun invoke(samples: FloatArray): Int {
                                if (request.sessionId != currentSessionId.get()) return 0
                                chunks.add(samples)
                                sentenceFrames += samples.size
                                return 1
                            }
                        }

                        // Hold the native-engine lock while generating. A reload that arrives now
                        // bumps the session (the callback returns 0), then waits here for this
                        // call to return before releasing the engine.
                        fun generate(text: String, config: GenerationConfig): Boolean = synchronized(nativeEngineLock) {
                            if (request.sessionId != currentSessionId.get()) return@synchronized false
                            val engine = tts ?: return@synchronized false
                            engine.generateWithConfigAndCallback(text, config, callback)
                            true
                        }

                        var generated = generate(generationText, generationConfig)
                        if (!generated) break

                        if (phonemePlan != null && sentenceFrames == 0) {
                            // The model rejected the phoneme input (for example a non-Piper VITS
                            // variant). Keep the word audible by falling back to the text path.
                            Log.w(
                                "SherpaTtsEngine",
                                "Phoneme synthesis returned no audio; retrying with text" +
                                    (if (nativeDebugLogging) ": ${sentenceSpeech.text.take(80)}" else ""),
                            )
                            chunks.clear()
                            sentenceFrames = 0
                            val rewritten = SpeechTextPreparer.prepareNormalized(sentenceSpeech, lexiconIndex)
                            boundarySpeech = rewritten
                            sentenceText = rewritten.text
                            generationText = sentenceText
                            generationConfig = genConfig
                            generated = generate(generationText, generationConfig)
                            if (!generated) break
                        }

                        val sentenceSamples = concatenate(chunks, sentenceFrames)
                        // Prefer exact timings from the forced aligner; the character-weight
                        // estimate covers the first playback (while the package downloads) and any
                        // utterance the aligner cannot match.
                        val aligned = if (sentenceFrames > 0) {
                            alignSentence(sentenceSamples, sampleRate, sentenceText)
                        } else {
                            null
                        }
                        val alignedBoundaries = aligned
                            ?.let { alignedWordBoundaries(sentenceText, it, sampleRate, sentenceFrames) }
                            ?.takeIf { it.isNotEmpty() }
                        val boundaries = (alignedBoundaries ?: estimateWordBoundaries(sentenceText, sentenceFrames, sentenceSamples))
                            .map { boundary ->
                                boundary.copy(
                                    startSample = boundary.startSample + framesGenerated,
                                    endSample = boundary.endSample + framesGenerated,
                                )
                            }

                        // Boundaries go first so playback has them before the audio is queued.
                        // Merging restores one highlight per displayed word when the speech text
                        // split it (`ChatGPT` -> `c h a t g p t`, `multimodal` -> `multi modal`).
                        // The uncovered paragraph text keeps words joined by a dash separate.
                        val mapped = mergeAdjacentBoundaries(
                            mapToSource(boundarySpeech, boundaries),
                            request.text,
                        )
                        if (mapped.isNotEmpty()) {
                            eventChannel.send(AudioStreamEvent.Boundaries(mapped))
                        }
                        if (sentenceFrames > 0) {
                            eventChannel.sendAudio(sentenceSamples, audioChunkFrames)
                            // Narra synthesizes one sentence per call, so Sherpa's own pause
                            // scaling cannot cover the gap between sentences. Append it here,
                            // after the audio but before the next sentence's frames.
                            val pauseFrames = if (sentenceIndex < sentences.lastIndex) {
                                extraPauseMs.coerceAtLeast(0) * sampleRate / 1000
                            } else {
                                0
                            }
                            if (pauseFrames > 0) {
                                eventChannel.sendAudio(FloatArray(pauseFrames), audioChunkFrames)
                            }
                            framesGenerated += sentenceFrames + pauseFrames
                        }
                    }
                    eventChannel.send(AudioStreamEvent.Finished)
                } catch (e: CancellationException) {
                    // Cancelled by stop()/release()/reinitialize; not a synthesis failure.
                    throw e
                } catch (_: ClosedSendChannelException) {
                    // The stream was closed because its session was stopped while it was still being
                    // filled. The audio is obsolete, so there is nothing to report.
                } catch (e: Exception) {
                    Log.e("SherpaTtsEngine", "Synthesis failed", e)
                    _state.value = TtsState.Error(e.message ?: "Synthesis failed")
                } finally {
                    // Always close the channel; otherwise playAudioStream blocks forever on the
                    // channel loop and playback is wedged after a synthesis error.
                    eventChannel.close()
                }
            }
        }

        playbackJob = scope.launch(Dispatchers.Default) {
            for (stream in synthesizedQueue) {
                if (stream.sessionId != currentSessionId.get()) {
                    Log.d("SherpaTtsEngine", "Skipping stale audio: ${stream.utteranceId}")
                    stream.eventChannel.close()
                    continue
                }
                playAudioStream(stream)
            }
        }

        monitorJob = scope.launch(Dispatchers.Default) {
            // Progress can only change while a stream is registered, so an idle or paused engine
            // must not wake up 50 times a second. `playAudioStream` signals right after it adds its
            // StreamPlaybackInfo, and `updatePlaybackProgress` removes that entry when the stream
            // finishes (including a stream that produced no audio), so the loop parks again once
            // the list drains and never sleeps past a registration.
            while (isActive) {
                if (!hasActiveStreams()) {
                    playbackSignal.receive()
                    continue
                }
                updatePlaybackProgress()
                delay(20.milliseconds)
            }
        }
    }

    private fun hasActiveStreams(): Boolean = synchronized(activeStreams) { activeStreams.isNotEmpty() }

    private fun updatePlaybackProgress() {
        val track = synchronized(this) { audioTrack }

        // A stream that produced no audio (a blank paragraph) still has to report `Finished`, and
        // that must happen even when no track was ever created for it, so a missing track only
        // disables head-based progress rather than the whole monitor.
        val head = track?.let {
            try {
                if (it.state != AudioTrack.STATE_INITIALIZED) return
                it.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            } catch (_: Exception) {
                // Track might have been released just after our null check
                return
            }
        } ?: -1L

        synchronized(activeStreams) {
            val iterator = activeStreams.iterator()
            while (iterator.hasNext()) {
                val info = iterator.next()
                if (info.stream.sessionId != currentSessionId.get()) {
                    iterator.remove()
                    continue
                }

                val relativeHead = if (info.startFrame != -1L && head >= 0) {
                    framesPlayedSince(head, info.startFrame)
                } else {
                    -1L
                }

                if (
                    info.isWriteFinished &&
                    (info.totalFrames == 0 || (info.startFrame != -1L && relativeHead >= info.totalFrames))
                ) {
                    // This stream is finished playing (or produced no audio at all)
                    _state.value = TtsState.Finished(info.stream.utteranceId)
                    iterator.remove()
                    continue // IMPORTANT: Skip to next stream immediately
                }

                // If audio hasn't started playing yet but it's the current stream in the queue,
                // we report it as Speaking at position 0.
                if (info.startFrame == -1L || (relativeHead < info.totalFrames || !info.isWriteFinished)) {
                    // This is the currently playing (or about to play) stream

                    // If we have no boundaries AND it's not finished, we are in early synthesis.
                    if (info.boundaries.isEmpty() && !info.isWriteFinished) {
                        _state.value = TtsState.Buffering(info.stream.utteranceId)
                        break
                    }

                    // The spoken word is the last one that has started. Anchoring to the last
                    // start (instead of a containment test) also keeps the most recent word
                    // highlighted while the next sentence is still being synthesized.
                    val currentWord = if (relativeHead >= 0 && info.boundaries.isNotEmpty()) {
                        lastStartedBoundary(info.boundaries, relativeHead)
                            ?: info.boundaries.firstOrNull()
                    } else {
                        null
                    }

                    if (currentWord != null) {
                        val newState = TtsState.Speaking(
                            info.stream.utteranceId,
                            currentWord.startChar,
                            currentWord.endChar,
                            relativeHead.coerceAtLeast(0).toInt(),
                        )

                        // Only update if state actually changed or significantly progressed
                        val oldState = _state.value
                        if (oldState !is TtsState.Speaking ||
                            oldState.utteranceId != newState.utteranceId ||
                            oldState.start != newState.start ||
                            oldState.end != newState.end ||
                            abs(oldState.frame - newState.frame) > 200
                        ) { // Even lower threshold for higher frequency
                            _state.value = newState
                        }
                    } else if (info.startFrame == -1L) {
                        _state.value = TtsState.Buffering(info.stream.utteranceId)
                    }

                    // We only update the state for the oldest active stream that is still playing or pending
                    break
                }
            }
        }
    }

    private suspend fun playAudioStream(stream: SynthesizedAudioStream) {
        try {
            // Check session before starting
            if (stream.sessionId != currentSessionId.get()) return

            val outputSampleRate = stream.sampleRate

            val info = StreamPlaybackInfo(
                stream = stream,
                totalFrames = 0,
            )

            synchronized(activeStreams) { activeStreams.add(info) }
            // Wake the progress monitor: it parks while no stream is registered.
            playbackSignal.trySend(Unit)

            // Create the track together with the first chunk, not when the stream is queued.
            // AudioFlinger removes a track that has no data after ~0.5 s, and a slow model such as
            // Kokoro takes longer than that to produce its first sentence. Creating the track up
            // front leaves it removed before any audio is written, which makes playback silent.
            var playbackTrack: AudioTrack? = null
            var expandPreApi31Buffer = false

            // Frames of the current stream already queued in the track. Playback is held back until
            // a small prebuffer exists (see PREBUFFER_SECONDS) so the track cannot drain into an
            // underrun while the next sentence is still being synthesized.
            var framesBufferedForStream = 0
            val prebufferFrames = (outputSampleRate * PREBUFFER_SECONDS).coerceAtLeast(1)

            fun ensureTrack(): AudioTrack {
                playbackTrack?.let { return it }

                val track = synchronized(this@SherpaTtsEngine) {
                    // Note: `audioTrack` is a `var`, so read it into a local for the null check.
                    val existing = audioTrack
                    if (existing == null || currentSampleRate != outputSampleRate) {
                        existing?.let {
                            try {
                                it.flush()
                                it.stop()
                                it.release()
                            } catch (e: Exception) {
                                Log.w("SherpaTtsEngine", "Error releasing AudioTrack", e)
                            }
                        }

                        val minBufferBytes = AudioTrack.getMinBufferSize(
                            outputSampleRate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_FLOAT,
                        )
                        val minCapacityBytes = if (minBufferBytes > 0) {
                            minBufferBytes
                        } else {
                            (outputSampleRate / 10).coerceAtLeast(1) * Float.SIZE_BYTES
                        }
                        val capacityBytes = maxOf(
                            minCapacityBytes,
                            outputSampleRate * Float.SIZE_BYTES * BUFFER_SECONDS,
                        )

                        val newTrack = AudioTrack.Builder()
                            .setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(audioUsage)
                                    .setContentType(audioContentType)
                                    .build(),
                            )
                            .setAudioFormat(
                                AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                    .setSampleRate(outputSampleRate)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build(),
                            )
                            .setBufferSizeInBytes(capacityBytes)
                            .setTransferMode(AudioTrack.MODE_STREAM)
                            .build()

                        if (newTrack.state != AudioTrack.STATE_INITIALIZED) {
                            newTrack.release()
                            throw IllegalStateException("AudioTrack initialization failed")
                        }

                        // A 15 s buffer makes Android 12+ default startThresholdInFrames to seconds of
                        // audio, so short utterances (such as a single-word pronunciation preview)
                        // sit unmixed until AudioFlinger drops the track for underrun. Lower the
                        // start threshold so playback begins as soon as the first chunk arrives.
                        val capacityFrames = newTrack.bufferCapacityInFrames
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val startThreshold = computeStartThresholdFrames(
                                sampleRate = outputSampleRate,
                                minBufferBytes = minBufferBytes,
                                capacityFrames = capacityFrames,
                            )
                            newTrack.setStartThresholdInFrames(startThreshold)
                        } else {
                            val initialFrames = (minCapacityBytes / Float.SIZE_BYTES)
                                .coerceIn(1, capacityFrames)
                            newTrack.setBufferSizeInFrames(initialFrames)
                            expandPreApi31Buffer = true
                        }

                        newTrack.playbackParams = newTrack.playbackParams.setSpeed(playbackSpeed)
                        newTrack.setVolume(volume)
                        audioTrack = newTrack
                        currentSampleRate = outputSampleRate
                        framesWrittenToTrack = 0
                        newTrack
                    } else {
                        existing
                    }
                }

                playbackTrack = track
                return track
            }

            /**
             * Starts the track once `prebufferFrames` of this stream are queued, or unconditionally
             * when `force` is set (the stream ended, so it will never get more audio).
             * Returns false only when the track refused to start.
             */
            fun tryStartPlayback(track: AudioTrack, force: Boolean = false): Boolean {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) return true
                if (!force && framesBufferedForStream < prebufferFrames) return true
                return try {
                    track.play()
                    if (expandPreApi31Buffer) {
                        track.setBufferSizeInFrames(track.bufferCapacityInFrames)
                        expandPreApi31Buffer = false
                    }
                    true
                } catch (e: Exception) {
                    Log.e("SherpaTtsEngine", "AudioTrack start failed", e)
                    false
                }
            }

            for (event in stream.eventChannel) {
                if (stream.sessionId != currentSessionId.get()) break

                when (event) {
                    is AudioStreamEvent.Boundaries -> {
                        synchronized(activeStreams) {
                            info.boundaries.addAll(event.boundaries)
                        }
                    }
                    is AudioStreamEvent.Chunk -> {
                        val samples = event.samples
                        if (samples.isEmpty()) continue
                        ensureTrack()
                        var offset = 0
                        while (offset < samples.size && scope.isActive && stream.sessionId == currentSessionId.get()) {
                            val currentTrack = synchronized(this@SherpaTtsEngine) { audioTrack } ?: break

                            val toWrite = samples.size - offset
                            val written = try {
                                currentTrack.write(samples, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                            } catch (_: Exception) {
                                -1
                            }
                            if (written < 0) {
                                Log.e("SherpaTtsEngine", "AudioTrack write error: $written")
                                break
                            }
                            if (written == 0) {
                                // The buffer is full. Start if the prebuffer is already there;
                                // otherwise keep waiting for more audio to be queued.
                                tryStartPlayback(currentTrack)
                                delay(10.milliseconds) // Wait for buffer to clear
                                continue
                            }

                            if (info.startFrame == -1L) {
                                // Record where this stream starts in the track's frame sequence,
                                // not where playback is right now: non-blocking writes queue up
                                // to a buffer ahead of the playback head.
                                synchronized(activeStreams) {
                                    info.startFrame = framesWrittenToTrack and FRAME_COUNTER_MASK
                                }
                            }

                            framesWrittenToTrack += written
                            framesBufferedForStream += written
                            synchronized(activeStreams) { info.totalFrames += written }
                            offset += written

                            // A write can return 0 and the loop above still needs to make progress;
                            // starting here means a chunk larger than the prebuffer starts promptly.
                            if (!tryStartPlayback(currentTrack)) break
                        }
                    }
                    is AudioStreamEvent.Finished -> {
                        synchronized(activeStreams) { info.isWriteFinished = true }
                        // An utterance shorter than the prebuffer target must still start: this was
                        // all the audio it will ever have.
                        if (framesBufferedForStream > 0) {
                            playbackTrack?.let { tryStartPlayback(it, force = true) }
                        }
                        break
                    }
                }
            }

            // The channel can also close without `Finished` (a synthesis error or a stop). Flush
            // whatever was buffered instead of leaving it silent in the track; a stop has already
            // bumped the session, so its released track is not touched.
            if (framesBufferedForStream > 0 && stream.sessionId == currentSessionId.get()) {
                playbackTrack?.let { tryStartPlayback(it, force = true) }
            }
        } catch (e: CancellationException) {
            // The worker was restarted by stop()/release()/initialization; this is not a failure.
            throw e
        } catch (e: Exception) {
            Log.e("SherpaTtsEngine", "Playback failed", e)
            _state.value = TtsState.Error(e.message ?: "Playback failed")
        } finally {
            stream.eventChannel.close()
        }
    }

    /**
     * Sends [samples] as contiguous slices of at most [maxChunkFrames] frames.
     *
     * The per-stream event channel is bounded by event count, so slicing bounds the buffered audio
     * in bytes as well: without it one very long sentence (a paragraph without punctuation) would
     * still let a single event carry minutes of PCM.
     */
    private suspend fun Channel<AudioStreamEvent>.sendAudio(
        samples: FloatArray,
        maxChunkFrames: Int,
    ) {
        if (samples.isEmpty()) return
        val sliceFrames = maxChunkFrames.coerceAtLeast(1)
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(offset + sliceFrames, samples.size)
            send(AudioStreamEvent.Chunk(samples.copyOfRange(offset, end)))
            offset = end
        }
    }

    override fun speak(text: String, utteranceId: String) {
        if (!isAvailableForRequests()) {
            reportNoModelSelected()
            return
        }
        stop()
        enqueue(text, utteranceId)
    }

    override fun enqueue(text: String, utteranceId: String) {
        if (!isAvailableForRequests()) {
            reportNoModelSelected()
            return
        }
        // Never `trySend` into the bounded `utteranceQueue`: a full queue would silently drop the
        // paragraph. The single forwarder coroutine drains this hand-off queue in order and applies
        // backpressure on our behalf.
        pendingRequests.trySend(UtteranceRequest(text, utteranceId, currentSessionId.get()))
    }

    /**
     * Whether a request can be accepted. While the model is loading, [tts] is still `null` but a
     * voice *is* selected; rejecting the request there made switching from Android TTS to Sherpa
     * show "no voice selected" whenever playback started during the load. The request is kept in
     * [pendingRequests] and `startLoops` drains it once initialization finishes.
     */
    private fun isAvailableForRequests(): Boolean = tts != null || (selectedModelId != null && _state.value is TtsState.Initializing)

    private fun reportNoModelSelected() {
        _state.value = TtsState.Error("No Sherpa-ONNX model selected", TtsErrorReason.NO_MODEL_SELECTED)
    }

    override fun stop() {
        synchronized(this) {
            currentSessionId.incrementAndGet()
            // Reset sample rate to force AudioTrack recreation if needed next time
            currentSampleRate = -1
            drainQueues()
            synchronized(activeStreams) { activeStreams.clear() }

            try {
                audioTrack?.let { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        try {
                            track.pause()
                            track.flush()
                            track.stop()
                        } catch (_: Exception) {
                            // Ignore errors during stop/flush as track might already be in an invalid state
                        }
                        track.release()
                    }
                }
                audioTrack = null
                currentSampleRate = -1
                framesWrittenToTrack = 0
            } catch (e: Exception) {
                Log.e("SherpaTtsEngine", "Error stopping AudioTrack", e)
            }
        }

        if (_state.value !is TtsState.Initializing) {
            _state.value = TtsState.Ready
        }

        // Bounded queues make the synthesis loop suspend in `send()` when playback is not
        // draining, and draining those queues cannot wake a coroutine that is already suspended on
        // the per-stream event channel. That channel's consumer stops as soon as the session above
        // changes, so without cancelling the worker here the synthesis loop stays blocked forever
        // and every later `speak()`/`enqueue()` waits behind it in `utteranceQueue`. Restart the
        // loops for the new session; they are idle until the next request arrives.
        if (synthesisJob?.isActive == true || playbackJob?.isActive == true) {
            startLoops()
        }
    }

    override fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed
        scope.launch(Dispatchers.Main) {
            try {
                audioTrack?.let { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.playbackParams = track.playbackParams.setSpeed(speed)
                    }
                }
            } catch (e: Exception) {
                Log.e("SherpaTtsEngine", "Failed to set playback speed", e)
            }
        }
    }

    override fun setAudioAttributes(usage: Int, contentType: Int) {
        audioUsage = usage
        audioContentType = contentType
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        scope.launch(Dispatchers.Main) {
            try {
                audioTrack?.let { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.setVolume(volume)
                    }
                }
            } catch (e: Exception) {
                Log.e("SherpaTtsEngine", "Failed to set volume", e)
            }
        }
    }

    // NOTE: The ONNX models still do not expose native word timestamps through `GeneratedAudio`
    // (samples and sampleRate only, as of v2.0.4). Word highlighting therefore uses Sherpa's
    // `ForcedAligner` on each synthesized sentence, with `estimateWordBoundaries` as the fallback
    // while the aligner package is being downloaded or when an utterance cannot be aligned.
    override fun release() {
        currentSessionId.incrementAndGet()
        requestForwarderJob?.cancel()
        synthesisJob?.cancel()
        playbackJob?.cancel()
        monitorJob?.cancel()

        // Never free the native engine while a generate call is still inside it.
        synchronized(nativeEngineLock) {
            tts?.release()
            tts = null
            lexiconIndex = null
            phonemePlanner = null
        }
        currentLanguage = null
        releaseForcedAligner()

        synchronized(this) {
            audioTrack?.release()
            audioTrack = null

            // Reset initialization guards and queues so the engine can be re-initialized if reused.
            currentModelId = null
            lastSettingsSignature = null
            currentSampleRate = -1

            drainQueues()
            synchronized(activeStreams) { activeStreams.clear() }

            _state.value = TtsState.Idle
        }
    }

    /**
     * Empties every queue between `enqueue` and the playback loop.
     *
     * Draining frees a producer suspended in `synthesizedQueue.send`, but it cannot wake one that is
     * already blocked on a per-stream event channel; [stop] and a model reload cancel the worker
     * loops for that. Producers also check `currentSessionId` themselves, and a closed stream
     * channel is handled as "obsolete audio" in the synthesis loop.
     */
    private fun drainQueues() {
        while (utteranceQueue.tryReceive().isSuccess) { /* consume */ }
        while (pendingRequests.tryReceive().isSuccess) { /* consume */ }
        var result = synthesizedQueue.tryReceive()
        while (result.isSuccess) {
            result.getOrNull()?.eventChannel?.close()
            result = synthesizedQueue.tryReceive()
        }
    }

    companion object {
        private const val FRAME_COUNTER_MASK = 0xFFFFFFFFL
        private const val FRAME_COUNTER_WRAP = 0x1_0000_0000L

        /**
         * Sentences are matched to their audio by the forced aligner. Words are whitespace tokens
         * of the synthesized sentence; a token made only of punctuation produces no interval, so
         * both sides are filtered the same way.
         */
        private val SPOKEN_TOKEN = Regex("\\S+")

        /**
         * Converts aligner output into character-anchored playback boundaries, in samples relative
         * to the start of the aligned audio (the caller adds the sentence's position in the stream,
         * like it does for [estimateWordBoundaries]).
         *
         * The aligner reports one interval per whitespace token that contains at least one letter or
         * digit, in transcript order; silences are reported as empty intervals and are dropped.
         * Returns `null` when the two sides do not line up, which happens for a sentence the model
         * could not align or a transcript it resolved differently, so the caller can keep the
         * estimated timings instead of highlighting the wrong word.
         */
        internal fun alignedWordBoundaries(
            text: String,
            words: List<AlignedWord>,
            sampleRate: Int,
            totalFrames: Int,
        ): List<WordBoundary>? {
            if (words.isEmpty() || sampleRate <= 0 || totalFrames <= 0) return null

            val tokens = spokenTokens(text)
            if (tokens.size != words.size) return null

            val boundaries = ArrayList<WordBoundary>(tokens.size)
            var previousEnd = 0
            words.forEachIndexed { index, word ->
                val token = tokens[index]
                val start = (word.startSeconds * sampleRate).roundToInt()
                val end = (word.endSeconds * sampleRate).roundToInt()
                // Clamping keeps the highlight monotonic and non-overlapping: an overlapping or
                // malformed interval would otherwise make it flicker back onto the previous word.
                val clampedStart = start.coerceIn(previousEnd, totalFrames)
                val clampedEnd = end.coerceIn(clampedStart, totalFrames)
                previousEnd = clampedEnd
                boundaries.add(WordBoundary(token.first, token.last + 1, clampedStart, clampedEnd))
            }
            return boundaries.takeIf { it.isNotEmpty() }
        }

        /** Whitespace tokens the aligner can match: it ignores punctuation-only tokens. */
        internal fun spokenTokens(text: String): List<IntRange> = SPOKEN_TOKEN.findAll(text)
            .mapNotNull { it.range.trimWordSeparators(text) }
            .filter { range -> range.any { text[it].isLetterOrDigit() } }
            .toList()

        /**
         * Drops quote marks and brackets that hug a token (`'quoted'`, `(word)`) so the highlight
         * covers the word, not the wrapping punctuation. Apostrophes inside a word (`don't`) are not
         * separators, so they survive.
         */
        private fun IntRange.trimWordSeparators(text: String): IntRange? {
            var start = first
            var end = last
            while (start <= end && text.isHighlightSeparatorAt(start)) start++
            while (end >= start && text.isHighlightSeparatorAt(end)) end--
            return if (start <= end) start..end else null
        }

        /**
         * Merges boundaries whose displayed ranges touch or overlap. One displayed word can be
         * spoken as several tokens — [SpeechTextPreparer] spells an unknown name
         * (`ChatGPT` -> `c h a t g p t`) or splits a compound (`multimodal` -> `multi modal`) — and
         * each token maps back into the same word, so they must become a single highlight.
         *
         * Touching ranges are only merged when the character they meet on is part of a word. A
         * typographic dash is rewritten to `", "` for pronunciation, so the token before it ends on
         * the dash and the next token starts on the following letter; those ranges touch but are
         * two displayed words (`photograph—annotated`) and must stay separate highlights.
         */
        internal fun mergeAdjacentBoundaries(
            boundaries: List<WordBoundary>,
            sourceText: String,
        ): List<WordBoundary> {
            if (boundaries.size < 2) return boundaries
            val merged = ArrayList<WordBoundary>(boundaries.size)
            for (boundary in boundaries) {
                val previous = merged.lastOrNull()
                if (previous != null && shouldMerge(previous, boundary, sourceText)) {
                    merged[merged.lastIndex] = previous.copy(
                        endChar = maxOf(previous.endChar, boundary.endChar),
                        endSample = maxOf(previous.endSample, boundary.endSample),
                    )
                } else {
                    merged.add(boundary)
                }
            }
            return merged
        }

        /**
         * Whether [boundary] is another slice of the word [previous] highlights.
         *
         * Overlapping ranges always belong together. Ranges that only touch belong together unless
         * the character before the meeting point separates words, which keeps a dash between two
         * words from swallowing both into one highlight.
         */
        private fun shouldMerge(
            previous: WordBoundary,
            boundary: WordBoundary,
            sourceText: String,
        ): Boolean {
            if (boundary.startChar < previous.endChar) return true
            if (boundary.startChar > previous.endChar) return false
            val lastChar = previous.endChar - 1
            val separated = (lastChar in sourceText.indices && sourceText.isHighlightSeparatorAt(lastChar)) ||
                (boundary.startChar in sourceText.indices && sourceText.isHighlightSeparatorAt(boundary.startChar))
            return !separated
        }

        /**
         * How long a failed aligner download waits before playback tries it again. The package is
         * ~47 MB, so a retry loop while offline would be worse than the estimate it replaces.
         */
        private const val ALIGNER_RETRY_DELAY_MS = 10 * 60 * 1000L

        /**
         * Files [createModelConfig] hands to Sherpa-ONNX, relative to the install directory.
         *
         * The native library logs a warning and calls `abort()` when one of them is missing, so
         * [initializeEngine] checks this list before constructing [OfflineTts]. Keep it aligned
         * with the paths built in `createModelConfig`.
         */
        internal fun requiredModelFiles(type: TtsModelType): List<String> = when (type) {
            TtsModelType.VITS -> listOf("model.onnx", "tokens.txt")
            TtsModelType.MATCHA -> listOf("model.onnx", "vocoder.onnx", "tokens.txt")
            TtsModelType.KOKORO -> listOf("model.onnx", "voices.bin", "tokens.txt")
            TtsModelType.ZIPVOICE -> listOf("encoder.onnx", "decoder.onnx", "tokens.txt")
            TtsModelType.KITTEN -> listOf("model.onnx", "voices.bin", "tokens.txt")
            TtsModelType.POCKET -> listOf(
                "lm_flow.onnx",
                "lm_main.onnx",
                "encoder.onnx",
                "decoder.onnx",
                "text_conditioner.onnx",
                "vocab.json",
                "token_scores.json",
            )
            TtsModelType.SUPERTONIC -> listOf(
                "duration_predictor.onnx",
                "text_encoder.onnx",
                "vector_estimator.onnx",
                "vocoder.onnx",
                "tts.json",
                "unicode_indexer.onnx",
                "voice_style.bin",
            )
        }

        /** Required files that [modelDir] does not contain. */
        internal fun missingModelFiles(modelDir: File, type: TtsModelType): List<String> = requiredModelFiles(type).filterNot { File(modelDir, it).isFile }

        /**
         * Requests the synthesis loop may hold. Together with [SYNTHESIZED_QUEUE_CAPACITY] this caps
         * how far synthesis can run ahead of the speaker: the queue holds text, not audio, but a
         * deeply queued request means audio for it will be synthesized next.
         */
        private const val UTTERANCE_QUEUE_CAPACITY = 2

        /** Synthesized streams waiting for playback; see [utteranceQueue]. */
        private const val SYNTHESIZED_QUEUE_CAPACITY = 2

        /**
         * Events (word boundaries plus audio slices) a single stream may buffer before its producer
         * suspends. Each audio slice is [AUDIO_CHUNK_SECONDS] long, so this bounds a stream to a few
         * seconds of PCM no matter how long one sentence is.
         */
        private const val EVENT_CHANNEL_CAPACITY = 4

        /** Granularity of the PCM slices sent through the per-stream event channel. */
        private const val AUDIO_CHUNK_SECONDS = 1

        /**
         * Audio held back before the first `play()` of a fresh track. Starting after ~50 ms of
         * buffered audio (the start threshold) drains into an underrun whenever the next sentence is
         * still being synthesized, so a stream waits for this much audio (or for its `Finished`
         * event when it is shorter) before it starts draining. An utterance shorter than this, such
         * as the single-word pronunciation preview, starts as soon as synthesis finishes.
         */
        private const val PREBUFFER_SECONDS = 1

        /**
         * AudioTrack buffer, in seconds of mono float audio. Kokoro can spend several seconds
         * generating the next sentence, which is longer than a small buffer, so this must be
         * large enough to let synthesis run ahead of playback. It only costs a few MB.
         */
        private const val BUFFER_SECONDS = 15

        /** Punctuation that ends a spoken sentence, matching Sherpa's own sentence frontends. */
        private const val SENTENCE_TERMINATORS = ".!?;:。！？；：…\n"

        /** Characters that belong to the sentence before them, e.g. a closing quote. */
        private const val SENTENCE_CLOSERS = "\"')]}»”’"

        /**
         * Sentences shorter than this are grouped with their neighbours. Models with a character
         * frontend (Kokoro, Matcha, Kitten, ZipVoice) do the same internally; grouping them here
         * avoids handing an abbreviation such as "Dr." to the engine as a standalone sentence.
         */
        private const val MIN_WORDS_PER_SEGMENT = 5

        /**
         * Start threshold in frames for [AudioTrack]: ~50 ms (or the HAL minimum, if smaller),
         * clamped to [1, capacityFrames]. Keeping this small prevents Android 12+ from waiting for
         * seconds of buffered audio before starting playback on short clips.
         */
        internal fun computeStartThresholdFrames(
            sampleRate: Int,
            minBufferBytes: Int,
            capacityFrames: Int,
        ): Int {
            val safeCapacity = capacityFrames.coerceAtLeast(1)
            val minFrames = if (minBufferBytes > 0) {
                (minBufferBytes / Float.SIZE_BYTES).coerceAtLeast(1)
            } else {
                (sampleRate / 10).coerceAtLeast(1)
            }
            val targetFrames = minOf(minFrames, (sampleRate / 20).coerceAtLeast(1))
            return targetFrames.coerceIn(1, safeCapacity)
        }

        /**
         * Distance from [startFrame] to [head] in the AudioTrack's 32-bit frame counter, handling
         * the counter wrapping back to zero after ~27 hours of audio. Exposed for tests.
         */
        internal fun framesPlayedSince(head: Long, startFrame: Long): Long = (head - (startFrame and FRAME_COUNTER_MASK) + FRAME_COUNTER_WRAP) and FRAME_COUNTER_MASK

        /**
         * The last boundary that has already started at [relativeHead], or `null` before the first
         * one. Boundaries arrive in playback order, so `startSample` is monotonic and the monitor
         * can binary search instead of scanning the list 50 times a second. The caller falls back
         * to the first boundary, exactly as the previous linear scan did.
         */
        internal fun lastStartedBoundary(
            boundaries: List<WordBoundary>,
            relativeHead: Long,
        ): WordBoundary? {
            var low = 0
            var high = boundaries.lastIndex
            var found = -1
            while (low <= high) {
                val middle = (low + high) ushr 1
                if (relativeHead >= boundaries[middle].startSample.toLong()) {
                    found = middle
                    low = middle + 1
                } else {
                    high = middle - 1
                }
            }
            return if (found >= 0) boundaries[found] else null
        }

        /**
         * Splits speech-ready text into sentence-sized segments that can be synthesized one at a
         * time. Whitespace around each sentence is trimmed; the returned ranges index [text].
         * Short sentences are grouped so that segments are at least [MIN_WORDS_PER_SEGMENT] words
         * where the text allows it.
         */
        internal fun splitIntoSentences(
            text: String,
            minWords: Int = MIN_WORDS_PER_SEGMENT,
        ): List<IntRange> {
            if (text.isEmpty()) return emptyList()

            val sentences = mutableListOf<IntRange>()
            var start = 0
            var index = 0
            // Depth of '(' and '[' at the current position: a period inside an unclosed bracket is
            // part of an aside such as "(e.g. a hazard symbol)" and cannot end a sentence.
            var openBrackets = 0
            while (index < text.length) {
                val c = text[index]
                when (c) {
                    '(', '[' -> openBrackets++
                    ')', ']' -> openBrackets = (openBrackets - 1).coerceAtLeast(0)
                }
                // A decimal point is not a sentence end ("3.14" survives normalization edge cases).
                val isDecimalPoint =
                    c == '.' &&
                        index > 0 &&
                        index + 1 < text.length &&
                        text[index - 1].isDigit() &&
                        text[index + 1].isDigit()
                // Abbreviations and initialisms ("Mr.", "e.g.", "U.S.", "J. R. R.") end with a
                // period that is not a sentence end either.
                val isAbbreviationPoint = c == '.' && isAbbreviationPeriod(text, index)
                if (c in SENTENCE_TERMINATORS && !isDecimalPoint && !isAbbreviationPoint && openBrackets == 0) {
                    var end = index + 1
                    while (end < text.length && text[end] in SENTENCE_TERMINATORS) end++
                    while (end < text.length && text[end] in SENTENCE_CLOSERS) end++
                    addSentence(text, start, end, sentences)
                    start = end
                    index = end
                } else {
                    index++
                }
            }
            if (start < text.length) addSentence(text, start, text.length, sentences)

            return splitLongSegments(text, mergeShortSentences(text, sentences, minWords))
        }

        /**
         * Longest segment handed to one `generate` call.
         *
         * A segment is delivered to playback only after it has been fully synthesized and aligned,
         * and phones synthesize this voice at roughly 1.5x real time. A 350-character sentence
         * therefore kept its own first sample back for many seconds, which playback heard as
         * silence at the start of that sentence once the preceding (short) paragraph had finished.
         * Splitting at clause punctuation shortens the wait for the first sample while leaving
         * ordinary sentences untouched.
         */
        private const val MAX_SEGMENT_CHARS = 140

        /** Shortest piece a clause split may produce, so "Yes," does not become its own segment. */
        private const val MIN_CLAUSE_CHARS = 50

        /** Punctuation that can end a clause without ending the sentence. */
        private const val CLAUSE_BREAKS = ",;:—–…"

        /**
         * Splits segments longer than [MAX_SEGMENT_CHARS] at the last clause boundary that fits, so
         * the engine starts producing audio sooner. The split never falls inside parentheses,
         * brackets or a token ("1,000", "https://…"), and a segment without a usable boundary is
         * left whole rather than cut mid-phrase.
         */
        private fun splitLongSegments(
            text: String,
            segments: List<IntRange>,
        ): List<IntRange> {
            if (segments.isEmpty()) return segments
            val result = ArrayList<IntRange>(segments.size)
            for (segment in segments) {
                var start = segment.first
                while (segment.last - start + 1 > MAX_SEGMENT_CHARS) {
                    val limit = minOf(start + MAX_SEGMENT_CHARS, segment.last)
                    var splitEnd = -1
                    var openBrackets = 0
                    for (index in start..limit) {
                        when (text[index]) {
                            '(', '[' -> openBrackets++
                            ')', ']' -> openBrackets = (openBrackets - 1).coerceAtLeast(0)
                            else -> Unit
                        }
                        if (openBrackets != 0 || index - start < MIN_CLAUSE_CHARS) continue
                        clauseBreakEnd(text, index)?.let { splitEnd = it }
                    }
                    if (splitEnd <= start) break
                    result.add(start until splitEnd)
                    start = splitEnd
                    while (start <= segment.last && text[start].isWhitespace()) start++
                }
                if (start <= segment.last) result.add(start..segment.last)
            }
            return result
        }

        /**
         * Exclusive end of the clause starting before [index] when [index] is clause punctuation
         * followed by whitespace, including any closing quote or bracket in between. `null` for a
         * comma inside a token such as "1,000" or the colon of a URL.
         */
        private fun clauseBreakEnd(text: String, index: Int): Int? {
            if (text[index] !in CLAUSE_BREAKS) return null
            var end = index + 1
            while (end < text.length && text[end] in SENTENCE_CLOSERS) end++
            if (end < text.length && !text[end].isWhitespace()) return null
            return end
        }

        /**
         * Abbreviations whose trailing period does not end a sentence. Compared lower-case against
         * the dotted run that contains the period, so "e.g." is recognized at either dot.
         */
        private val SENTENCE_ABBREVIATIONS = setOf(
            "mr.",
            "mrs.",
            "ms.",
            "dr.",
            "prof.",
            "st.",
            "sr.",
            "jr.",
            "vs.",
            "etc.",
            "e.g.",
            "i.e.",
            "a.m.",
            "p.m.",
            "no.",
            "fig.",
            "approx.",
        )

        /** Longest segment of a dotted initialism such as "U.S." or "Ph.D.". */
        private const val DOTTED_INITIALISM_MAX_SEGMENT = 3

        /**
         * Whether the period at [periodIndex] belongs to an abbreviation or a dotted initialism
         * rather than ending a sentence.
         *
         * The whole run of letters and dots around the period is inspected, so a split can never
         * fall between the letters of "e.g.", "U.S." or "Ph.D."; a single capital letter is an
         * initial, as in "J. R. R. Tolkien". Returns false for anything that is not a period.
         */
        internal fun isAbbreviationPeriod(text: String, periodIndex: Int): Boolean {
            if (periodIndex !in text.indices || text[periodIndex] != '.') return false
            var start = periodIndex
            while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '.')) start--
            var end = periodIndex
            while (end < text.length && (text[end].isLetter() || text[end] == '.')) end++
            val run = text.substring(start, end)
            if (run.lowercase() in SENTENCE_ABBREVIATIONS) return true

            val segments = run.split('.').filter { it.isNotEmpty() }
            if (segments.size >= 2 && segments.all { it.length <= DOTTED_INITIALISM_MAX_SEGMENT }) {
                return true
            }
            return segments.size == 1 &&
                segments[0].length == 1 &&
                segments[0][0].isUpperCase() &&
                run.endsWith('.')
        }

        private fun addSentence(text: String, from: Int, to: Int, sentences: MutableList<IntRange>) {
            var start = from
            var end = to
            while (start < end && text[start].isWhitespace()) start++
            while (end > start && text[end - 1].isWhitespace()) end--
            if (start < end) sentences.add(start until end)
        }

        private fun mergeShortSentences(
            text: String,
            sentences: List<IntRange>,
            minWords: Int,
        ): List<IntRange> {
            if (sentences.size < 2) return sentences

            val merged = mutableListOf<IntRange>()
            var groupStart = -1
            var groupEnd = -1
            var groupWords = 0
            for (sentence in sentences) {
                if (groupStart == -1) groupStart = sentence.first
                groupEnd = sentence.last
                groupWords += wordCount(text, sentence)
                if (groupWords >= minWords) {
                    merged.add(groupStart..groupEnd)
                    groupStart = -1
                    groupWords = 0
                }
            }
            if (groupStart != -1) {
                if (merged.isEmpty()) {
                    merged.add(groupStart..groupEnd)
                } else {
                    merged[merged.lastIndex] = merged.last().first..groupEnd
                }
            }
            return merged
        }

        private fun wordCount(text: String, range: IntRange): Int {
            var count = 0
            var inWord = false
            for (index in range) {
                val isWhitespace = text[index].isWhitespace()
                if (!isWhitespace && !inWord) count++
                inWord = !isWhitespace
            }
            return count
        }

        private fun concatenate(chunks: List<FloatArray>, totalFrames: Int): FloatArray {
            if (chunks.isEmpty()) return FloatArray(0)
            if (chunks.size == 1) return chunks[0]
            val samples = FloatArray(totalFrames)
            var offset = 0
            for (chunk in chunks) {
                System.arraycopy(chunk, 0, samples, offset, chunk.size)
                offset += chunk.size
            }
            return samples
        }

        /**
         * Rewrites boundary offsets from the synthesized text back to the displayed text.
         * Boundaries whose range cannot be mapped are dropped rather than reported out of bounds.
         */
        internal fun mapToSource(
            speech: NormalizedSpeech,
            boundaries: List<WordBoundary>,
        ): List<WordBoundary> = boundaries.mapNotNull { boundary ->
            val range = speech.sourceRange(boundary.startChar, boundary.endChar) ?: return@mapNotNull null
            WordBoundary(range.first, range.last + 1, boundary.startSample, boundary.endSample)
        }

        /**
         * Model types whose text frontend is a lexicon in Sherpa-ONNX 2.x. Pocket and Supertonic
         * ship their own character frontends and expose no lexicon config. Exposed for tests.
         */
        internal fun requiresLexicon(type: TtsModelType): Boolean = when (type) {
            TtsModelType.VITS,
            TtsModelType.MATCHA,
            TtsModelType.KOKORO,
            TtsModelType.ZIPVOICE,
            TtsModelType.KITTEN,
            -> true
            TtsModelType.POCKET,
            TtsModelType.SUPERTONIC,
            -> false
        }

        /**
         * Model types whose native implementation accepts `GenerationConfig.phonemeCodepoints`.
         * ZipVoice explicitly ignores it; Pocket and Supertonic have their own character frontends
         * and no lexicon, so the text path is already correct for them. Exposed for tests.
         */
        internal fun supportsPhonemeInput(type: TtsModelType): Boolean = when (type) {
            TtsModelType.VITS,
            TtsModelType.MATCHA,
            TtsModelType.KOKORO,
            TtsModelType.KITTEN,
            -> true
            TtsModelType.ZIPVOICE,
            TtsModelType.POCKET,
            TtsModelType.SUPERTONIC,
            -> false
        }

        /**
         * The bundled letter-to-sound rules are English-only. Other languages must fail back to
         * the lexicon/text path until a language-specific G2P is added. Exposed for tests.
         */
        internal fun hasPronunciationFallback(language: String): Boolean = ModelLexicons.primarySubtag(language) == "en"

        /**
         * Estimates per-word sample boundaries using a character-weight heuristic. Exposed for tests.
         */
        internal fun estimateWordBoundaries(
            text: String,
            totalSamples: Int,
            samples: FloatArray?,
        ): List<WordBoundary> {
            val boundaries = mutableListOf<WordBoundary>()
            if (text.isEmpty() || totalSamples == 0) return boundaries

            // 1. Detect actual speech bounds if we have the full audio
            var speechStart = 0
            var speechEnd = totalSamples

            if (samples != null) {
                val bounds = detectSpeechBounds(samples)
                // Only trust bounds if they don't seem like the whole thing anyway
                if (bounds.first > samples.size * 0.01 || bounds.second < samples.size * 0.99) {
                    speechStart = bounds.first
                    speechEnd = bounds.second
                }
            }

            val speechSamples = (speechEnd - speechStart).coerceAtLeast(1)

            // 2. Calculate weighted length of the text. Prefix sums keep this linear in the text
            // length even for long sentences.
            val weights = FloatArray(text.length + 1)
            for (index in text.indices) {
                weights[index + 1] = weights[index] + getCharWeight(text[index])
            }
            val totalWeight = weights[text.length].coerceAtLeast(1.0f)

            // 3. Find the words. Match the aligner's notion of a token: punctuation-only runs such
            // as the "(" and ")" the normalizer separates from a word get no interval, so they must
            // not become a highlight of their own or merge into the adjacent word.
            val matches = spokenTokens(text)
            if (matches.isEmpty()) return emptyList()

            matches.forEach { match ->
                val startChar = match.first
                val endChar = match.last + 1

                // Weight-based heuristic: use the weight of characters before and within the word
                val weightBefore = weights[startChar]
                val weightInWord = weights[endChar] - weightBefore

                val wordStartSample = speechStart + (weightBefore / totalWeight * speechSamples).toInt()
                val wordEndSample = speechStart + ((weightBefore + weightInWord) / totalWeight * speechSamples).toInt()

                boundaries.add(WordBoundary(startChar, endChar, wordStartSample, wordEndSample))
            }

            return boundaries
        }

        internal fun detectSpeechBounds(samples: FloatArray): Pair<Int, Int> {
            val threshold = 0.005f // More sensitive threshold
            var start = 0
            // Search first 40% for start
            val startLimit = (samples.size * 0.4).toInt()
            while (start < startLimit && start < samples.size && abs(samples[start]) < threshold) {
                start++
            }

            var end = samples.size - 1
            // Search last 40% for end
            val endLimit = (samples.size * 0.6).toInt()
            while (end > endLimit && end > 0 && abs(samples[end]) < threshold) {
                end--
            }

            return Pair(start, end)
        }

        internal fun getCharWeight(c: Char): Float = when (c) {
            '.', '!', '?' -> 3.0f // Significant pause
            ',', ';', ':', '-' -> 2.0f // Medium pause
            ' ' -> 1.2f // Gap between words
            '(', ')', '[', ']', '{', '}', '"', '\'' -> 0.1f // Usually quick
            else -> 1.0f // Standard character duration
        }
    }
}
