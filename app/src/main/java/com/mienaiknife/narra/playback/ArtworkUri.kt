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

import android.net.Uri
import androidx.core.net.toUri
import com.mienaiknife.narra.domain.models.Article
import java.io.File

/**
 * Artwork the system media controls should show for [this] article, or `null` when it has none.
 *
 * Feed thumbnails and imported EPUB covers are cached on disk ([Article.localImageUrl]); using that
 * copy keeps the notification from downloading an image the device already has. Anything else has
 * to be an http(s) URL, because a bare string would be parsed as a relative URI.
 */
internal fun Article.artworkUri(): Uri? {
    val local = localImageUrl
    if (!local.isNullOrBlank()) return File(local).toUri()
    val remote = imageUrl ?: feedImageUrl
    return remote?.takeIf { it.startsWith("http") }?.toUri()
}

/**
 * Model handed to Coil for the notification artwork. Unlike [artworkUri] this accepts a plain file
 * path, which is what the on-disk image cache stores.
 */
internal fun Article.artworkModel(): String? = localImageUrl ?: imageUrl ?: feedImageUrl
