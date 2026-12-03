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
package com.mienaiknife.narra.data.workers

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mienaiknife.narra.domain.repository.ArticleRepository
import com.mienaiknife.narra.domain.repository.FeedRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException

@HiltWorker
class FeedRefreshWorker
@AssistedInject
constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val feedRepository: FeedRepository,
    private val articleRepository: ArticleRepository,
) : CoroutineWorker(context, params) {
    // Periodic work: retry transient failures a bounded number of times, then let the next
    // scheduled period handle it rather than returning a terminal failure.
    override suspend fun doWork(): Result = try {
        val result = feedRepository.refreshFeeds()
        if (result.isSuccess) {
            pruneOldArticleContent()
            Result.success()
        } else {
            val error = result.exceptionOrNull()
            android.util.Log.e("FeedRefreshWorker", "Feed refresh failed: ${error?.message}")
            if (error.isRetryable() && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.e("FeedRefreshWorker", "Exception in FeedRefreshWorker", e)
        if (e.isRetryable() && runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
    }

    /**
     * Drops the stored HTML of feed articles that left the Inbox and Queue long ago; their metadata
     * stays, and the content can be fetched again. A failure only means the blobs survive until the
     * next periodic refresh, so it must never turn a successful refresh into a retry.
     */
    private suspend fun pruneOldArticleContent() {
        try {
            articleRepository.pruneOldArticleContent(MAX_ARTICLE_CONTENT_AGE_DAYS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("FeedRefreshWorker", "Could not prune old article content", e)
        }
    }

    private companion object {
        /** How long a feed article keeps its (potentially large) content blob after it is read. */
        const val MAX_ARTICLE_CONTENT_AGE_DAYS = 30
    }
}
