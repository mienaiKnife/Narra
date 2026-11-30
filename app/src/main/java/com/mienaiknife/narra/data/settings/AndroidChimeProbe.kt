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
package com.mienaiknife.narra.data.settings

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import com.mienaiknife.narra.utils.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Framework-backed [ChimeProbe].
 *
 * The metadata retriever can report a duration for a container that the platform cannot actually
 * play, so a successful prepare on a throwaway [MediaPlayer] is part of the check. Anything that
 * throws while reading the file is treated as "not decodable" rather than surfacing a raw exception
 * to the settings screen.
 */
@Singleton
class AndroidChimeProbe
@Inject
constructor() : ChimeProbe {

    override suspend fun durationMs(file: File): Long? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: return@withContext null
            if (duration <= 0L) return@withContext null
            if (!isDecodable(file)) return@withContext null
            duration
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Chime is not a readable media file", e)
            null
        } catch (e: RuntimeException) {
            Log.e(TAG, "Chime could not be probed", e)
            null
        } finally {
            retriever.release()
        }
    }

    private fun isDecodable(file: File): Boolean {
        val player = MediaPlayer()
        return try {
            player.setDataSource(file.absolutePath)
            player.prepare()
            true
        } catch (e: IOException) {
            Log.e(TAG, "Chime failed to decode", e)
            false
        } catch (e: RuntimeException) {
            Log.e(TAG, "Chime failed to decode", e)
            false
        } finally {
            player.release()
        }
    }

    private companion object {
        const val TAG = "AndroidChimeProbe"
    }
}
