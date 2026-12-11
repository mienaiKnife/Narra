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
package com.mienaiknife.narra.data.remote

import com.mienaiknife.narra.data.local.entities.FeedEntity
import com.mienaiknife.narra.domain.models.Article

interface RemoteFeedDataSource {
    /**
     * Fetches and parses an RSS feed from the given URL.
     * Returns a FeedEntity with metadata.
     */
    suspend fun fetchFeedMetadata(url: String): Result<FeedEntity>

    /**
     * Fetches articles from a given feed URL.
     */
    suspend fun fetchArticles(feed: FeedEntity): Result<FetchArticlesResult>

    /**
     * Reads only the article page's prefix and returns its preview image, if any.
     *
     * A successful `null` means the page was reached or definitively rejected the request
     * (404/410, blocked, rate-limited only after a real answer), so callers can stop retrying. A
     * failure means the request did not complete (network error, 5xx, 408, 429) and a later
     * refresh may try again.
     */
    suspend fun fetchArticleImageUrl(url: String): Result<String?>

    data class FetchArticlesResult(
        val articles: List<Article>,
        val feedTitle: String?,
    )
}
