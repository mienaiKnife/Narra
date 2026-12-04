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

import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.repository.CustomPronunciationRepository
import com.mienaiknife.narra.domain.repository.ModelRepository
import com.mienaiknife.narra.playback.PlaybackSettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class SherpaTtsEngineErrorTest {
    private lateinit var modelRepository: ModelRepository
    private lateinit var settingsManager: PlaybackSettingsManager
    private lateinit var pronunciationRepository: CustomPronunciationRepository
    private lateinit var engine: SherpaTtsEngine
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        modelRepository = mock(ModelRepository::class.java)
        settingsManager = mock(PlaybackSettingsManager::class.java)
        pronunciationRepository = mock(CustomPronunciationRepository::class.java)

        // Mocking settings flows to avoid null pointer exceptions during init
        `when`(settingsManager.ttsModelId).thenReturn(MutableStateFlow(null))
        `when`(settingsManager.sherpaVoiceOverrides).thenReturn(MutableStateFlow(emptyMap()))
        `when`(modelRepository.getAvailableModels()).thenReturn(MutableStateFlow(emptyList()))
        `when`(pronunciationRepository.observeAll()).thenReturn(MutableStateFlow(emptyList()))

        engine = SherpaTtsEngine(modelRepository, settingsManager, pronunciationRepository)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Simulates the settings flow having emitted a selected voice while it is still loading. */
    private fun selectModel(modelId: String) {
        val field = SherpaTtsEngine::class.java.getDeclaredField("selectedModelId")
        field.isAccessible = true
        field.set(engine, modelId)
    }

    @Test
    fun testSpeakTransitionsToErrorStateWhenNoModelSelected() {
        // Force the state to Idle to test our change specifically.
        val stateField = SherpaTtsEngine::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(engine) as MutableStateFlow<TtsState>).value = TtsState.Idle

        engine.speak("Hello", "1")

        val currentState = engine.state.value
        assertTrue(currentState is TtsState.Error)
        assertEquals("No Sherpa-ONNX model selected", (currentState as TtsState.Error).message)
    }

    @Test
    fun testEnqueueTransitionsToErrorStateWhenNoModelSelected() {
        val stateField = SherpaTtsEngine::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(engine) as MutableStateFlow<TtsState>).value = TtsState.Idle

        engine.enqueue("Hello", "1")

        val currentState = engine.state.value
        assertTrue(currentState is TtsState.Error)
        assertEquals("No Sherpa-ONNX model selected", (currentState as TtsState.Error).message)
    }

    @Test
    fun testSpeakDuringInitializationDoesNotReportMissingModel() {
        // A freshly constructed engine starts in `Initializing` after a voice has been selected;
        // that means the voice is still loading, not that no voice was selected.
        selectModel("model")
        engine.speak("Hello", "1")

        assertTrue(engine.state.value is TtsState.Initializing)
    }

    @Test
    fun testEnqueueDuringInitializationDoesNotReportMissingModel() {
        selectModel("model")
        engine.enqueue("Hello", "1")

        assertTrue(engine.state.value is TtsState.Initializing)
    }

    @Test
    fun testSpeakErrorsWhenInitializingWithoutASelectedModel() {
        // The engine starts `Initializing`, but until the settings flow reveals a selected voice,
        // starting playback must still report the missing model instead of waiting forever.
        engine.speak("Hello", "1")

        assertTrue(engine.state.value is TtsState.Error)
    }

    @Test
    fun testSpeakErrorsWhenNoModelSelectedEvenIfStateIsNotIdle() {
        val stateField = SherpaTtsEngine::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (stateField.get(engine) as MutableStateFlow<TtsState>).value = TtsState.Ready

        engine.speak("Hello", "1")

        assertTrue(engine.state.value is TtsState.Error)
    }

    @Test
    fun testReleaseResetsStateToIdle() {
        engine.release()

        assertEquals(TtsState.Idle, engine.state.value)
    }

    @Test
    fun testStopRestartsWorkersInsteadOfLeavingSynthesisBlocked() {
        val startLoops = SherpaTtsEngine::class.java.getDeclaredMethod("startLoops")
        startLoops.isAccessible = true
        startLoops.invoke(engine)

        val synthesisJobField = SherpaTtsEngine::class.java.getDeclaredField("synthesisJob")
        synthesisJobField.isAccessible = true
        val playbackJobField = SherpaTtsEngine::class.java.getDeclaredField("playbackJob")
        playbackJobField.isAccessible = true

        try {
            val oldSynthesis = synthesisJobField.get(engine) as Job
            val oldPlayback = playbackJobField.get(engine) as Job

            engine.stop()

            val newSynthesis = synthesisJobField.get(engine) as Job
            val newPlayback = playbackJobField.get(engine) as Job
            assertNotSame(oldSynthesis, newSynthesis)
            assertNotSame(oldPlayback, newPlayback)
            assertTrue(oldSynthesis.isCancelled)
            assertTrue(oldPlayback.isCancelled)
            assertTrue(newSynthesis.isActive)
            assertTrue(newPlayback.isActive)
        } finally {
            engine.release()
        }
    }
}
