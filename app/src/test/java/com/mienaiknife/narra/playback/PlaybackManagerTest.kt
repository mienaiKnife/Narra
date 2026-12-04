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

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mienaiknife.narra.domain.TtsEngine
import com.mienaiknife.narra.domain.TtsState
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.models.ContentBlock
import com.mienaiknife.narra.domain.models.RichText
import com.mienaiknife.narra.domain.models.SpeakableText
import com.mienaiknife.narra.domain.repository.ArticleRepository
import com.mienaiknife.narra.service.PlaybackService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackManagerTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var manager: PlaybackManager
    private lateinit var repository: ArticleRepository
    private lateinit var ttsPlayer: TtsPlayer
    private lateinit var engine: FakeTtsEngine
    private lateinit var settingsManager: PlaybackSettingsManager
    private val queueFlow = MutableStateFlow<List<Article>>(emptyList())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        settingsManager = mock {
            on { autoPlayNext } doReturn flowOf(true)
            on { readAltText } doReturn flowOf(false)
            on { shortenHyperlinks } doReturn flowOf(false)
            on { playChimeAndTitle } doReturn flowOf(false)
            on { lastArticleId } doReturn flowOf(null)
            on { fastForwardSkipTime } doReturn flowOf("15s")
            on { rewindSkipTime } doReturn flowOf("15s")
            on { pauseForInterruptions } doReturn flowOf(true)
            on { pauseOnDisconnect } doReturn flowOf(true)
        }
        whenever { settingsManager.setLastArticleId(any()) }.thenReturn(Unit)
        repository = mock()
        whenever(repository.getQueueArticles()).thenReturn(queueFlow)
        whenever { repository.markAsFinished(any()) }.thenReturn(Unit)
        engine = FakeTtsEngine()
        ttsPlayer = TtsPlayer(context, engine, settingsManager)
        manager = PlaybackManager(context, ttsPlayer, repository, mock(), settingsManager)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cycleSpeed advances through the speed steps`() {
        assertEquals(1.0f, manager.playbackSpeed.value)
        manager.cycleSpeed()
        assertEquals(1.25f, manager.playbackSpeed.value)
        manager.cycleSpeed()
        assertEquals(1.5f, manager.playbackSpeed.value)
        manager.cycleSpeed()
        assertEquals(2.0f, manager.playbackSpeed.value)
        manager.cycleSpeed()
        assertEquals(0.75f, manager.playbackSpeed.value)
        manager.cycleSpeed()
        assertEquals(1.0f, manager.playbackSpeed.value)
    }

    @Test
    fun `setCurrentArticle exposes the article immediately`() {
        val article = Article(id = "article-1", title = "Title", source = "Source")
        manager.setCurrentArticle(article, playWhenReady = false)
        assertEquals(article, manager.currentArticle.value)
    }

    /**
     * Finishing an article removes it from the queue. While the next article is still being
     * fetched, that queue update must not clear the current article: the reader treats a null
     * article as "the queue is over" and closes before auto-play swaps in the next one.
     */
    @Test
    fun `keeps the current article while the next one is still loading`() {
        val first = Article(
            id = "article-1",
            title = "First",
            source = "Source",
            content = "<p>first</p>",
            isInQueue = true,
            queueOrder = 0,
        )
        val second = Article(
            id = "article-2",
            title = "Second",
            source = "Source",
            content = "<p>second</p>",
            isInQueue = true,
            queueOrder = 1,
        )
        queueFlow.value = listOf(first, second)

        manager.setCurrentArticle(first, playWhenReady = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(first, manager.currentArticle.value)

        // The next article's queue read stays pending while the queue update arrives.
        whenever(repository.getQueueArticles()).thenReturn(
            flow {
                delay(100)
                emit(listOf(second))
            },
        )
        manager.skipNext()
        // The finished article leaves the queue while the next article is still loading.
        queueFlow.value = listOf(second)
        dispatcher.scheduler.advanceTimeBy(50)

        assertEquals("the reader must stay on the finished article until the swap", first, manager.currentArticle.value)

        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(second, manager.currentArticle.value)
    }

    /**
     * Tapping a word in the reader resumes the shared [TtsPlayer] without going through
     * [PlaybackManager.togglePlayPause]. That used to leave PlaybackService unstarted, so no
     * MediaSession existed and Bluetooth buttons were dropped by the manifest receiver.
     */
    @Test
    fun `starting playback without the play button starts the playback service`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val article = Article(id = "article-1", title = "Title", source = "Source")
        ttsPlayer.speak(article, listOf(SpeakableText("one two three")), playWhenReady = false)

        manager.seekToWord(paragraphIndex = 0, wordRange = 0..0)
        shadowOf(Looper.getMainLooper()).idle()

        val startedService = shadowOf(application).nextStartedService
        assertNotNull("PlaybackService was not started", startedService)
        assertEquals(PlaybackService::class.java.name, startedService.component?.className)
    }

    @Test
    fun `a play request made before restore starts the restored article`() {
        val article = Article(
            id = "article-1",
            title = "Title",
            source = "Source",
            content = "<p>one two three</p>",
            isInQueue = true,
        )
        val blocks = listOf(ContentBlock.Paragraph(RichText("one two three")))

        // A widget action can cold-start the process and request play before PlaybackManager's
        // asynchronous last-article restore finishes. The restore is paused by default, so the
        // request has to survive it.
        manager.togglePlayPause()
        manager.setCurrentArticle(article, blocks = blocks, playWhenReady = false)

        val deadline = System.currentTimeMillis() + 2_000L
        while (!ttsPlayer.playWhenReady && System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertTrue("the restored article should start playing", ttsPlayer.playWhenReady)
    }

    @Test
    fun `buffering is exposed while the engine starts speaking`() {
        val article = Article(id = "article-1", title = "Title", source = "Source")
        ttsPlayer.speak(article, listOf(SpeakableText("one two three")), playWhenReady = true)
        ttsPlayer.triggerStateInvalidation()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("expected buffering before the engine speaks", manager.isBuffering.value)

        engine.emit(TtsState.Speaking("0"))
        dispatcher.scheduler.advanceUntilIdle()
        ttsPlayer.triggerStateInvalidation()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("buffering should end once audio starts", manager.isBuffering.value)
    }

    private class FakeTtsEngine : TtsEngine {
        private val _state = MutableStateFlow<TtsState>(TtsState.Idle)
        override val state: StateFlow<TtsState> = _state

        fun emit(state: TtsState) {
            _state.value = state
        }

        override fun speak(
            text: String,
            utteranceId: String,
        ) = Unit

        override fun enqueue(
            text: String,
            utteranceId: String,
        ) = Unit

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
