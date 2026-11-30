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
import android.media.MediaPlayer
import com.mienaiknife.narra.R
import com.mienaiknife.narra.domain.repository.ChimeRepository
import com.mienaiknife.narra.utils.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Plays the chime that precedes a queued article's title announcement.
 *
 * Both the automatic article transition and the settings preview go through here so the sound a
 * user auditions is exactly the sound that plays during playback. A custom chime that fails to load
 * falls back to the bundled one instead of leaving the transition silent.
 */
@Singleton
class ChimePlayer
@Inject
constructor(
    @param:ApplicationContext private val context: Context,
    private val chimeRepository: ChimeRepository,
) {
    private var activePlayer: MediaPlayer? = null

    /**
     * Plays the configured chime and suspends until it finishes, fails, or the caller is cancelled.
     * A call made while another chime is playing replaces it.
     */
    suspend fun play() {
        val player = createPlayer() ?: return
        synchronized(this) {
            activePlayer?.let(::releaseQuietly)
            activePlayer = player
        }

        try {
            suspendCancellableCoroutine { continuation ->
                player.setOnCompletionListener {
                    clearAndRelease(player)
                    if (continuation.isActive) continuation.resume(Unit)
                }
                player.setOnErrorListener { failed, _, _ ->
                    clearAndRelease(failed)
                    if (continuation.isActive) continuation.resume(Unit)
                    true
                }
                continuation.invokeOnCancellation { clearAndRelease(player) }
                player.start()
            }
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Could not start the chime", e)
            clearAndRelease(player)
        }
    }

    private suspend fun createPlayer(): MediaPlayer? {
        val custom = withContext(Dispatchers.IO) { chimeRepository.customChimeFile() }
        if (custom != null) {
            val player = withContext(Dispatchers.IO) {
                val candidate = MediaPlayer()
                try {
                    candidate.setDataSource(custom.absolutePath)
                    candidate.prepare()
                    candidate
                } catch (e: IOException) {
                    Log.e(TAG, "Custom chime could not be played; using the default", e)
                    releaseQuietly(candidate)
                    null
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Custom chime could not be played; using the default", e)
                    releaseQuietly(candidate)
                    null
                }
            }
            if (player != null) return player
        }
        return MediaPlayer.create(context, R.raw.chime_default)
    }

    private fun clearAndRelease(player: MediaPlayer) {
        synchronized(this) {
            if (activePlayer === player) activePlayer = null
        }
        releaseQuietly(player)
    }

    private fun releaseQuietly(player: MediaPlayer) {
        try {
            player.release()
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Could not release the chime player", e)
        }
    }

    private companion object {
        const val TAG = "ChimePlayer"
    }
}
