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
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.preview.ExperimentalGlancePreviewApi
import androidx.glance.preview.Preview
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.mienaiknife.narra.MainActivity
import com.mienaiknife.narra.R
import com.mienaiknife.narra.ui.theme.DarkColorScheme
import com.mienaiknife.narra.utils.DateUtils
import java.io.File

class NarraWidget : GlanceAppWidget() {

    companion object {
        val DarkThemeColors = ColorProviders(DarkColorScheme)
        private val ARTICLE_ID_KEY = androidx.glance.action.ActionParameters.Key<String>(MainActivity.EXTRA_ARTICLE_ID)
    }

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val imagePath = prefs[WidgetManager.KEY_IMAGE_PATH]
            val bitmap = if (!imagePath.isNullOrEmpty()) {
                val file = File(imagePath)
                if (file.exists()) {
                    BitmapFactory.decodeFile(file.absolutePath)
                } else {
                    null
                }
            } else {
                null
            }

            GlanceTheme(colors = DarkThemeColors) {
                WidgetContent(
                    articleId = prefs[WidgetManager.KEY_ARTICLE_ID]?.takeIf { it.isNotEmpty() },
                    title = prefs[WidgetManager.KEY_ARTICLE_TITLE]?.takeIf { it.isNotEmpty() }
                        ?: LocalContext.current.getString(R.string.widget_no_article),
                    isPlaying = prefs[WidgetManager.KEY_IS_PLAYING] ?: false,
                    isBuffering = prefs[WidgetManager.KEY_IS_BUFFERING] ?: false,
                    progress = prefs[WidgetManager.KEY_PROGRESS] ?: 0f,
                    duration = prefs[WidgetManager.KEY_DURATION] ?: 0L,
                    showRemainingTime = prefs[WidgetManager.KEY_SHOW_REMAINING_TIME] ?: true,
                    playbackSpeed = prefs[WidgetManager.KEY_PLAYBACK_SPEED] ?: 1.0f,
                    artwork = bitmap,
                )
            }
        }
    }

    @Composable
    fun WidgetContent(
        articleId: String?,
        title: String?,
        isPlaying: Boolean,
        isBuffering: Boolean,
        progress: Float,
        duration: Long,
        showRemainingTime: Boolean,
        playbackSpeed: Float,
        artwork: android.graphics.Bitmap?,
    ) {
        val totalDurationAtSpeed = (duration / playbackSpeed).toLong()
        val currentPosition = (progress * totalDurationAtSpeed).toLong()
        val remainingTime = totalDurationAtSpeed - currentPosition

        val timeText = if (totalDurationAtSpeed > 0) {
            val elapsedStr = DateUtils.formatElapsedTime(currentPosition, totalDurationAtSpeed)
            val durationStr = if (showRemainingTime) {
                "-${DateUtils.formatElapsedTime(remainingTime, totalDurationAtSpeed)}"
            } else {
                DateUtils.formatElapsedTime(totalDurationAtSpeed, totalDurationAtSpeed)
            }
            "$elapsedStr / $durationStr"
        } else {
            ""
        }

        val titleText = title ?: LocalContext.current.getString(R.string.widget_no_article)
        val bufferingDesc = LocalContext.current.getString(R.string.reader_buffering_desc)

        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(GlanceTheme.colors.background)
                .padding(8.dp),
        ) {
            Row(
                modifier = GlanceModifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Article Icon
                val imageProvider = if (artwork != null) {
                    ImageProvider(artwork)
                } else {
                    ImageProvider(R.drawable.ic_launcher_foreground)
                }

                val articleIconModifier = GlanceModifier
                    .size(64.dp)
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.surface)

                Box(
                    modifier = if (articleId != null) {
                        articleIconModifier.clickable(
                            actionStartActivity<MainActivity>(
                                actionParametersOf(ARTICLE_ID_KEY to articleId),
                            ),
                        )
                    } else {
                        articleIconModifier
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = imageProvider,
                        contentDescription = LocalContext.current.getString(R.string.widget_artwork_desc),
                        modifier = GlanceModifier.fillMaxSize(),
                        contentScale = androidx.glance.layout.ContentScale.Crop,
                    )
                }

                Spacer(modifier = GlanceModifier.width(12.dp))

                // Content Column
                Column(
                    modifier = GlanceModifier.defaultWeight().fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Row 1: Title
                    Text(
                        text = titleText,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        ),
                        maxLines = 1,
                    )

                    // Row 2: Time
                    if (timeText.isNotEmpty()) {
                        Text(
                            text = timeText,
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurface,
                            ),
                            maxLines = 1,
                        )
                    }

                    // Row 3: Controls
                    Row(
                        modifier = GlanceModifier.fillMaxWidth().height(36.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = GlanceModifier.defaultWeight().fillMaxHeight().clickable(
                                actionRunCallback<PlaybackActionCallback>(
                                    PlaybackActionCallback.createParameters(PlaybackActionCallback.ACTION_SKIP_BACKWARD),
                                ),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                provider = ImageProvider(R.drawable.ic_rewind),
                                contentDescription = LocalContext.current.getString(R.string.widget_rewind_desc),
                                colorFilter = ColorFilter.tint(GlanceTheme.colors.onBackground),
                                modifier = GlanceModifier.size(32.dp),
                            )
                        }
                        Box(
                            modifier = GlanceModifier
                                .defaultWeight()
                                .fillMaxHeight()
                                .clickable(
                                    actionRunCallback<PlaybackActionCallback>(
                                        PlaybackActionCallback.createParameters(PlaybackActionCallback.ACTION_TOGGLE),
                                    ),
                                )
                                .then(
                                    if (isBuffering) {
                                        GlanceModifier.semantics {
                                            contentDescription = bufferingDesc
                                        }
                                    } else {
                                        GlanceModifier
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isBuffering) {
                                // Sherpa model loading and first-sentence synthesis can both take
                                // several seconds. The slot stays tappable so it can still cancel.
                                CircularProgressIndicator(
                                    modifier = GlanceModifier.size(28.dp),
                                    color = GlanceTheme.colors.primary,
                                )
                            } else {
                                Image(
                                    provider = ImageProvider(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                                    contentDescription = if (isPlaying) LocalContext.current.getString(R.string.action_pause) else LocalContext.current.getString(R.string.action_play),
                                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onBackground),
                                    modifier = GlanceModifier.size(32.dp),
                                )
                            }
                        }
                        Box(
                            modifier = GlanceModifier.defaultWeight().fillMaxHeight().clickable(
                                actionRunCallback<PlaybackActionCallback>(
                                    PlaybackActionCallback.createParameters(PlaybackActionCallback.ACTION_SKIP_FORWARD),
                                ),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                provider = ImageProvider(R.drawable.ic_fast_forward),
                                contentDescription = LocalContext.current.getString(R.string.widget_ff_desc),
                                colorFilter = ColorFilter.tint(GlanceTheme.colors.onBackground),
                                modifier = GlanceModifier.size(32.dp),
                            )
                        }
                        Box(
                            modifier = GlanceModifier.defaultWeight().fillMaxHeight().clickable(
                                actionRunCallback<PlaybackActionCallback>(
                                    PlaybackActionCallback.createParameters(PlaybackActionCallback.ACTION_SKIP_NEXT),
                                ),
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                provider = ImageProvider(R.drawable.ic_skip_next),
                                contentDescription = LocalContext.current.getString(R.string.widget_skip_next_desc),
                                colorFilter = ColorFilter.tint(GlanceTheme.colors.onBackground),
                                modifier = GlanceModifier.size(32.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(widthDp = 320, heightDp = 80)
@Composable
fun NarraWidgetPreview() {
    GlanceTheme(colors = NarraWidget.DarkThemeColors) {
        NarraWidget().WidgetContent(
            articleId = "sample_id",
            title = "Extremely Long Article Title That Should Be Truncated",
            isPlaying = true,
            isBuffering = false,
            progress = 0.5f,
            duration = 3600000L,
            showRemainingTime = true,
            playbackSpeed = 1.0f,
            artwork = null,
        )
    }
}

@OptIn(ExperimentalGlancePreviewApi::class)
@Preview(widthDp = 320, heightDp = 80)
@Composable
fun NarraWidgetLoadingPreview() {
    GlanceTheme(colors = NarraWidget.DarkThemeColors) {
        NarraWidget().WidgetContent(
            articleId = "sample_id",
            title = "Synthesizing speech…",
            isPlaying = false,
            isBuffering = true,
            progress = 0f,
            duration = 0L,
            showRemainingTime = true,
            playbackSpeed = 1.0f,
            artwork = null,
        )
    }
}
