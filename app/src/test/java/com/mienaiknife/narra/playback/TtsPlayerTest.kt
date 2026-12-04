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
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mienaiknife.narra.domain.TtsEngine
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.models.RichText
import com.mienaiknife.narra.domain.models.RichTextSpan
import com.mienaiknife.narra.domain.models.SpeakableText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class TtsPlayerTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var engine: FakeTtsEngine
    private lateinit var player: TtsPlayer

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        engine = FakeTtsEngine()
        player = TtsPlayer(context, engine, PlaybackSettingsManager(context))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `setMediaItems with an empty list does not throw`() {
        player.setMediaItems(emptyList())
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun `speak with no paragraphs is idle rather than stuck buffering`() {
        player.speak(Article(id = "article-1", title = "Empty", source = "Test"), emptyList())
        assertEquals(Player.STATE_IDLE, player.playbackState)
    }

    @Test
    fun `speak enqueues only the look-ahead window instead of the whole article`() {
        player.speak(article(), paragraphs(50), playWhenReady = true)

        assertEquals(listOf("0"), engine.spokenIds)
        // Ten-word paragraphs are four seconds of estimated speech, so the 30 s window holds the
        // next eight. The rest of the article must stay untouched.
        assertEquals((1..8).map { it.toString() }, engine.enqueuedIds)
    }

    @Test
    fun `advancing playback slides the window forward`() {
        player.speak(article(), paragraphs(20), playWhenReady = true)
        assertEquals((1..8).map { it.toString() }, engine.enqueuedIds)

        emitAndSettle(TtsState.Speaking("1"))
        assertEquals((1..9).map { it.toString() }, engine.enqueuedIds)

        emitAndSettle(TtsState.Speaking("2"))
        assertEquals((1..10).map { it.toString() }, engine.enqueuedIds)

        // Every paragraph is queued at most once, in order.
        assertEquals(engine.enqueuedIds.distinct(), engine.enqueuedIds)
    }

    @Test
    fun `a non-final paragraph finishing keeps playing`() {
        player.speak(article(), paragraphs(5), playWhenReady = true)

        emitAndSettle(TtsState.Finished("3"))

        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun `playback reports buffering until the engine starts speaking`() {
        player.speak(article(), paragraphs(3), playWhenReady = true)
        player.triggerStateInvalidation()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)

        emitAndSettle(TtsState.Speaking("0"))

        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun `starting playback highlights a word while the engine starts`() {
        player.speak(article(), paragraphs(2), playWhenReady = true)

        assertEquals(0, player.getParagraphIndex())
        assertEquals(0..2, player.getWordRange())
    }

    @Test
    fun `a paragraph change highlights its first word before the engine speaks`() {
        player.speak(article(), paragraphs(2), playWhenReady = true)
        emitAndSettle(TtsState.Speaking("0"))

        emitAndSettle(TtsState.Buffering("1"))

        assertEquals(1, player.getParagraphIndex())
        assertEquals(0..2, player.getWordRange())
    }

    @Test
    fun `a speaking state without offsets keeps a word highlighted`() {
        player.speak(article(), paragraphs(2), playWhenReady = true)

        emitAndSettle(TtsState.Speaking("0"))

        assertEquals(0..2, player.getWordRange())
    }

    @Test
    fun `finishing a paragraph keeps its last word highlighted`() {
        player.speak(article(), paragraphs(2), playWhenReady = true)
        emitAndSettle(TtsState.Speaking("0", start = 4, end = 7))

        emitAndSettle(TtsState.Finished("0"))

        assertEquals(4..6, player.getWordRange())
    }

    @Test
    fun `seeking to a word reports buffering again until the engine speaks`() {
        player.speak(article(), paragraphs(3), playWhenReady = false)
        player.triggerStateInvalidation()
        assertEquals(Player.STATE_READY, player.playbackState)

        player.seekToWord(paragraphIndex = 1, wordRange = 0..0)
        player.triggerStateInvalidation()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)

        emitAndSettle(TtsState.Speaking("1"))

        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun `pausing while waiting for the engine clears buffering`() {
        player.speak(article(), paragraphs(3), playWhenReady = true)
        player.triggerStateInvalidation()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)

        player.pause()
        player.triggerStateInvalidation()

        assertEquals(Player.STATE_READY, player.playbackState)
    }

    @Test
    fun `the final paragraph finishing ends the article`() {
        player.speak(article(), paragraphs(5), playWhenReady = true)

        emitAndSettle(TtsState.Finished("4"))

        assertEquals(Player.STATE_ENDED, player.playbackState)
    }

    @Test
    fun `word highlighting inside a shortened URL covers the whole URL`() {
        val url = "https://example.com/very/long/path"
        val original = "Read $url now"
        val urlStart = original.indexOf(url)
        val richText = RichText(original, listOf(RichTextSpan(start = urlStart, end = urlStart + url.length, link = url)))
        val speakable = richText.toSpeakableText(" link to %s ")
        player.speak(article(), listOf(speakable), playWhenReady = false)

        val wordStart = speakable.text.indexOf("example.com")
        emitAndSettle(TtsState.Speaking("0", start = wordStart, end = wordStart + "example.com".length))

        assertEquals(urlStart until urlStart + url.length, player.getWordRange())
    }

    @Test
    fun `reported duration and position use estimated real time`() {
        player.speak(article(), paragraphs(3))

        // Ten words per paragraph at ESTIMATED_MS_PER_WORD each.
        assertEquals(3 * 10 * ESTIMATED_MS_PER_WORD, player.duration)
        assertEquals(0L, player.currentPosition)

        // A seek to 5 s must report ~5 s again: with the old "one second per paragraph" unit it
        // landed five paragraphs away, which is what threw relative seeks off by 6x.
        player.seekTo(5_000L)
        player.triggerStateInvalidation()
        assertEquals(1, player.getParagraphIndex())
        val position = player.currentPosition
        assertTrue("expected a real-time position near 5 s but was $position", position in 4_000L..6_000L)
    }

    private fun emitAndSettle(state: TtsState) {
        engine.emit(state)
        dispatcher.scheduler.advanceUntilIdle()
        // The player throttles state invalidation through a Handler; refresh the cached state
        // directly so assertions do not depend on the Robolectric looper having idled.
        player.triggerStateInvalidation()
    }

    private fun article() = Article(id = "article-1", title = "Testing", source = "Test")

    private fun paragraphs(count: Int): List<SpeakableText> = List(count) { SpeakableText("one two three four five six seven eight nine ten") }

    private class FakeTtsEngine : TtsEngine {
        private val _state = MutableStateFlow<TtsState>(TtsState.Idle)
        override val state: StateFlow<TtsState> = _state

        val spokenIds = mutableListOf<String>()
        val enqueuedIds = mutableListOf<String>()

        fun emit(state: TtsState) {
            _state.value = state
        }

        override fun speak(
            text: String,
            utteranceId: String,
        ) {
            spokenIds += utteranceId
        }

        override fun enqueue(
            text: String,
            utteranceId: String,
        ) {
            enqueuedIds += utteranceId
        }

        override fun stop() = Unit

        override fun setPlaybackSpeed(speed: Float) = Unit

        override fun setAudioAttributes(
            usage: Int,
            contentType: Int,
        ) = Unit

        override fun setVolume(volume: Float) = Unit

        override fun release() = Unit
    }
}
