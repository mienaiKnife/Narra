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
package com.mienaiknife.narra.ui.widget

import android.content.Context
import android.os.SystemClock
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class WidgetManager
@Inject
constructor(
    @param:ApplicationContext private val context: Context,
) {
    companion object {
        val KEY_IS_PLAYING = booleanPreferencesKey("is_playing")
        val KEY_IS_BUFFERING = booleanPreferencesKey("is_buffering")
        val KEY_ARTICLE_ID = stringPreferencesKey("article_id")
        val KEY_ARTICLE_TITLE = stringPreferencesKey("article_title")
        val KEY_ARTICLE_IMAGE_URL = stringPreferencesKey("article_image_url")
        val KEY_IMAGE_PATH = stringPreferencesKey("image_path")
        val KEY_PROGRESS = floatPreferencesKey("progress")
        val KEY_DURATION = longPreferencesKey("duration")
        val KEY_SHOW_REMAINING_TIME = booleanPreferencesKey("show_remaining_time")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")

        private const val ARTWORK_FILE_PREFIX = "widget_artwork_"

        /** Rewrite the widget once progress moved by at least one percent of the article. */
        private const val PROGRESS_WRITE_DELTA = 0.01f

        /** Also rewrite once at least this much playback time passed, whichever comes first. */
        private const val PROGRESS_WRITE_ELAPSED_MS = 15_000L

        /** How long a "no widget is pinned" result may be reused before checking again. */
        private const val NO_WIDGETS_RECHECK_MS = 30_000L

        fun artworkFile(context: Context, imageUrl: String): File = File(context.cacheDir, "$ARTWORK_FILE_PREFIX${imageUrl.hashCode()}.jpg")

        fun pruneArtwork(context: Context, keep: File?) {
            context.cacheDir
                .listFiles { file -> file.name.startsWith(ARTWORK_FILE_PREFIX) }
                ?.forEach { file -> if (file != keep) file.delete() }
        }
    }

    /**
     * The values last written to the widget. Playback position arrives once per second, so writing
     * unconditionally would re-render every RemoteView and rewrite the Glance state each second.
     */
    private data class WidgetSnapshot(
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val articleId: String?,
        val title: String?,
        val imageUrl: String?,
        val progress: Float,
        val duration: Long?,
        val showRemainingTime: Boolean,
        val playbackSpeed: Float,
    ) {
        fun hasSameMetadataAs(other: WidgetSnapshot): Boolean = isPlaying == other.isPlaying &&
            isBuffering == other.isBuffering &&
            articleId == other.articleId &&
            title == other.title &&
            imageUrl == other.imageUrl &&
            duration == other.duration &&
            showRemainingTime == other.showRemainingTime &&
            playbackSpeed == other.playbackSpeed

        fun progressChangedEnoughFor(next: WidgetSnapshot): Boolean {
            val delta = abs(next.progress - progress)
            if (delta >= PROGRESS_WRITE_DELTA) return true
            val durationMs = next.duration ?: return false
            return delta * durationMs >= PROGRESS_WRITE_ELAPSED_MS
        }
    }

    private var lastSnapshot: WidgetSnapshot? = null
    private var lastWidgetLookupMs = 0L
    private var noWidgetsPinned = false

    suspend fun updateState(
        isPlaying: Boolean,
        isBuffering: Boolean,
        articleId: String?,
        title: String?,
        imageUrl: String?,
        progress: Float?,
        duration: Long?,
        showRemainingTime: Boolean,
        playbackSpeed: Float,
    ) {
        val current =
            WidgetSnapshot(
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                articleId = articleId,
                title = title,
                imageUrl = imageUrl,
                progress = progress ?: 0f,
                duration = duration,
                showRemainingTime = showRemainingTime,
                playbackSpeed = playbackSpeed,
            )
        val previous = lastSnapshot
        val metadataChanged = previous == null || !previous.hasSameMetadataAs(current)
        val progressDue = previous != null && previous.progressChangedEnoughFor(current)
        if (!metadataChanged && !progressDue) return

        val nowMs = SystemClock.elapsedRealtime()
        if (!metadataChanged && noWidgetsPinned && nowMs - lastWidgetLookupMs < NO_WIDGETS_RECHECK_MS) {
            // Only the position ticked and no widget was pinned the last time it was checked: skip
            // the binder lookup for a while instead of paying for it every second. A real state
            // change or the recheck window brings a newly pinned widget back.
            return
        }

        lastSnapshot = current

        val glanceIds = GlanceAppWidgetManager(context).getGlanceIds(NarraWidget::class.java)
        lastWidgetLookupMs = nowMs
        noWidgetsPinned = glanceIds.isEmpty()
        if (glanceIds.isEmpty()) return

        val widget = NarraWidget()
        var shouldDownloadImage = false

        glanceIds.forEach { glanceId ->
            updateAppWidgetState(context, widget.stateDefinition, glanceId) { prefs ->
                val mutablePrefs = prefs.toMutablePreferences()
                val currentImageUrl = prefs[KEY_ARTICLE_IMAGE_URL] ?: ""
                if (imageUrl != null && imageUrl != currentImageUrl) {
                    shouldDownloadImage = true
                } else if (imageUrl == null && currentImageUrl.isNotEmpty()) {
                    // Clear image path if no image url
                    mutablePrefs.remove(KEY_IMAGE_PATH)
                    artworkFile(context, currentImageUrl).delete()
                }

                mutablePrefs.apply {
                    this[KEY_IS_PLAYING] = isPlaying
                    this[KEY_IS_BUFFERING] = isBuffering
                    if (articleId != null) this[KEY_ARTICLE_ID] = articleId else remove(KEY_ARTICLE_ID)
                    if (title != null) this[KEY_ARTICLE_TITLE] = title else remove(KEY_ARTICLE_TITLE)
                    this[KEY_ARTICLE_IMAGE_URL] = imageUrl ?: ""
                    this[KEY_PROGRESS] = progress ?: 0f
                    this[KEY_DURATION] = duration ?: 0L
                    this[KEY_SHOW_REMAINING_TIME] = showRemainingTime
                    this[KEY_PLAYBACK_SPEED] = playbackSpeed
                }
                mutablePrefs
            }

            widget.update(context, glanceId)
        }

        if (shouldDownloadImage && imageUrl != null) {
            enqueueImageDownload(imageUrl)
        }
    }

    private fun enqueueImageDownload(imageUrl: String) {
        val data =
            Data
                .Builder()
                .putString("image_url", imageUrl)
                .build()

        val request =
            OneTimeWorkRequestBuilder<WidgetImageWorker>()
                .setInputData(data)
                .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "widget_image_download",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}
