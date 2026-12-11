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
package com.mienaiknife.narra.data.repositories

import com.mienaiknife.narra.data.local.ImageDataSource
import com.mienaiknife.narra.data.local.ImageFileNames
import com.mienaiknife.narra.data.local.dao.ArticleDao
import com.mienaiknife.narra.data.local.dao.FeedDao
import com.mienaiknife.narra.data.local.entities.ArticleEntity
import com.mienaiknife.narra.data.local.entities.FeedEntity
import com.mienaiknife.narra.data.remote.RemoteFeedDataSource
import com.mienaiknife.narra.data.settings.DownloadSettingsManager
import com.mienaiknife.narra.domain.NarraError
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.domain.repository.FeedRepository
import com.mienaiknife.narra.ui.utils.NetworkMonitor
import com.mienaiknife.narra.ui.utils.UrlUtils
import com.mienaiknife.narra.utils.NotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import javax.inject.Inject

class FeedRepositoryImpl @Inject constructor(
    private val feedDao: FeedDao,
    private val articleDao: ArticleDao,
    private val remoteFeedDataSource: RemoteFeedDataSource,
    private val imageDataSource: ImageDataSource,
    private val networkMonitor: NetworkMonitor,
    private val downloadSettingsManager: DownloadSettingsManager,
    private val notificationHelper: NotificationHelper,
) : FeedRepository {

    private companion object {
        const val MAX_CONCURRENT_IMAGE_DOWNLOADS = 4

        /**
         * Article pages fetched to find a preview image during one refresh, shared across feeds.
         * Each is much heavier than an image download, so this stays deliberately small; items
         * that miss the budget are picked up by a later refresh.
         */
        const val MAX_IMAGE_LOOKUPS_PER_REFRESH = 5

        /** Full page requests are heavy, so only a couple run at once. */
        const val MAX_CONCURRENT_IMAGE_LOOKUPS = 2
    }

    override fun getAllFeeds(): Flow<List<FeedEntity>> = feedDao.getAllFeeds()

    override suspend fun subscribeToFeed(url: String): Result<String> = withContext(Dispatchers.IO) {
        val connectionCheck = checkConnection()
        if (connectionCheck.isFailure) {
            return@withContext Result.failure(connectionCheck.exceptionOrNull()!!)
        }

        remoteFeedDataSource.fetchFeedMetadata(url).mapCatching { feedEntity ->
            feedDao.insertFeed(feedEntity)
            refreshFeeds()
            feedEntity.title
        }
    }

    override suspend fun deleteFeed(url: String) = withContext(Dispatchers.IO) {
        articleDao.deleteArticlesByFeedUrlFromInbox(url)
        feedDao.deleteFeedByUrl(url)
        pruneOrphanedImages()
    }

    override suspend fun refreshFeeds(): Result<Unit> = withContext(Dispatchers.IO) {
        val connectionCheck = checkConnection()
        if (connectionCheck.isFailure) {
            return@withContext Result.failure(connectionCheck.exceptionOrNull()!!)
        }

        val feeds = feedDao.getAllFeeds().first()
        val failedFeeds = mutableListOf<NarraError.PartialRefresh.FeedFailure>()
        val imageLookupBudget = ImageLookupBudget(MAX_IMAGE_LOOKUPS_PER_REFRESH)

        for (feed in feeds) {
            val failure = NarraError.PartialRefresh.FeedFailure(
                title = feed.title.ifBlank { feed.url },
                url = feed.url,
            )
            remoteFeedDataSource.fetchArticles(feed).fold(
                onSuccess = { result ->
                    try {
                        processFeed(feed, result, imageLookupBudget)
                        feedDao.clearRefreshError(feed.url)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        feedDao.markRefreshFailed(feed.url)
                        failedFeeds += failure
                    }
                },
                onFailure = {
                    feedDao.markRefreshFailed(feed.url)
                    failedFeeds += failure
                },
            )
        }

        if (failedFeeds.isEmpty()) {
            Result.success(Unit)
        } else {
            Result.failure(
                NarraError.PartialRefresh(
                    failedFeeds = failedFeeds,
                    totalCount = feeds.size,
                ),
            )
        }
    }

    private suspend fun processFeed(
        feed: FeedEntity,
        result: RemoteFeedDataSource.FetchArticlesResult,
        imageLookupBudget: ImageLookupBudget,
    ) {
        val updatedTitle = result.feedTitle
        if (updatedTitle != null && updatedTitle != feed.title && !UrlUtils.isUrlOrDomainLike(updatedTitle)) {
            feedDao.insertFeed(feed.copy(title = updatedTitle))
        }

        val isFirstImport = articleDao.getArticleCountByFeedUrl(feed.url) == 0
        val inboxLimitStr = downloadSettingsManager.inboxInitialLimit.first()
        val inboxLimit = when (inboxLimitStr) {
            "All" -> Int.MAX_VALUE
            else -> inboxLimitStr.toIntOrNull() ?: 5
        }
        val sortedArticles = result.articles.sortedByDescending { it.publishedTimestamp ?: 0L }

        val urls = sortedArticles.mapNotNull { it.url }
        val existingByUrl =
            if (urls.isEmpty()) {
                emptyMap()
            } else {
                articleDao.getArticlesByUrls(urls).associateBy { it.url }
            }

        // Some feeds (Knight First Amendment Institute, for one) publish only a title and link.
        // When the item carries no image, read the article page prefix once to find its social
        // preview image. The lookup is budgeted so a large first import cannot become dozens of
        // page requests.
        val lookup =
            enrichMissingThumbnails(
                articles = sortedArticles,
                existingByUrl = existingByUrl,
                isFirstImport = isFirstImport,
                inboxLimit = inboxLimit,
                budget = imageLookupBudget,
            )
        val articles = lookup.articles

        // Only fetch thumbnails for articles that can actually be shown. Articles past the initial
        // limit are stored without a thumbnail (and never enter the Inbox or Queue), so downloading
        // their images would be wasted network and storage. Repeats of a URL are fetched once.
        val seenImageUrls = mutableSetOf<String?>()
        val articlesNeedingImages = mutableListOf<Article>()
        for ((index, article) in articles.withIndex()) {
            if (!seenImageUrls.add(article.url)) continue
            if (isFirstImport && index >= inboxLimit) continue
            articlesNeedingImages += article
        }

        val localImages = downloadFeedImages(articlesNeedingImages, existingByUrl)

        val seenUrls = mutableSetOf<String?>()
        for ((index, article) in articles.withIndex()) {
            // Feeds can repeat a link (e.g. multiple categories); process each URL once so it is
            // neither re-inserted nor notified twice within a single refresh.
            if (!seenUrls.add(article.url)) continue

            val existing = existingByUrl[article.url]
            val downloadedImage = localImages[article.id]
            val lookupAttempted = article.url != null && article.url in lookup.attemptedUrls
            when {
                existing == null -> {
                    val isOldOnFirstImport = isFirstImport && index >= inboxLimit
                    val articleEntity =
                        ArticleEntity(
                            id = article.id,
                            title = article.title,
                            source = updatedTitle ?: article.source,
                            content = null,
                            imageUrl = article.imageUrl,
                            localImageUrl = downloadedImage,
                            imageLookupAttempted = lookupAttempted,
                            url = article.url,
                            feedUrl = feed.url,
                            publishedAt = article.publishedAt,
                            publishedTimestamp = article.publishedTimestamp,
                            isFromFeed = true,
                            isInInbox = !isOldOnFirstImport,
                            isInQueue = false,
                            progress = 0.0f,
                            finishedAt = null,
                            lastPlayedAt = null,
                            createdAt = System.currentTimeMillis(),
                        )
                    articleDao.insertArticle(articleEntity)

                    if (feed.notificationsEnabled && !isFirstImport) {
                        notificationHelper.showNewArticleNotification(feed, articleEntity)
                    }
                }
                !existing.isFromFeed -> {
                    articleDao.insertArticle(
                        existing.copy(
                            isFromFeed = true,
                            feedUrl = feed.url,
                            source = updatedTitle ?: existing.source,
                            imageUrl = article.imageUrl ?: existing.imageUrl,
                            localImageUrl = existing.localImageUrl ?: downloadedImage,
                            imageLookupAttempted = existing.imageLookupAttempted || lookupAttempted,
                        ),
                    )
                }
                article.imageUrl != null && article.imageUrl != existing.imageUrl -> {
                    articleDao.updateArticleImage(
                        id = existing.id,
                        imageUrl = article.imageUrl,
                        localImageUrl = downloadedImage,
                    )
                }
                existing.localImageUrl == null && downloadedImage != null -> {
                    articleDao.updateLocalImageUrl(existing.id, downloadedImage)
                }
                lookupAttempted && !existing.imageLookupAttempted -> {
                    articleDao.markImageLookupAttempted(existing.id)
                }
            }
        }
    }

    /**
     * Fills in preview images the feed itself did not provide by reading each missing article's
     * page metadata. Only unique URLs inside the inbox window are considered, and [budget] limits
     * how many pages one refresh may fetch. A successful lookup with no image is remembered via
     * [ArticleEntity.imageLookupAttempted]; a failed request is not, so it can be retried later.
     */
    private suspend fun enrichMissingThumbnails(
        articles: List<Article>,
        existingByUrl: Map<String?, ArticleEntity>,
        isFirstImport: Boolean,
        inboxLimit: Int,
        budget: ImageLookupBudget,
    ): ThumbnailLookupResult {
        val candidates = linkedMapOf<String, Article>()
        for ((index, article) in articles.withIndex()) {
            if (isFirstImport && index >= inboxLimit) continue
            val url = article.url ?: continue
            if (!article.imageUrl.isNullOrBlank()) continue
            if (!UrlUtils.isPublicUrl(url)) continue
            if (candidates.containsKey(url)) continue
            val existing = existingByUrl[url]
            if (existing?.imageUrl != null || existing?.imageLookupAttempted == true) continue
            candidates[url] = article
        }
        if (candidates.isEmpty()) return ThumbnailLookupResult(articles, emptySet())

        // The budget is spent in feed order (newest first) and shared across feeds.
        val selected = candidates.keys.filter { budget.tryConsume() }
        if (selected.isEmpty()) return ThumbnailLookupResult(articles, emptySet())

        val results =
            coroutineScope {
                val semaphore = Semaphore(MAX_CONCURRENT_IMAGE_LOOKUPS)
                selected
                    .map { url ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                url to remoteFeedDataSource.fetchArticleImageUrl(url)
                            }
                        }
                    }.awaitAll()
            }

        val imageByUrl = mutableMapOf<String, String>()
        val attemptedUrls = mutableSetOf<String>()
        for ((url, lookupResult) in results) {
            lookupResult.fold(
                onSuccess = { imageUrl ->
                    // The page was reached, so "no image" is definitive and must not retry.
                    attemptedUrls += url
                    if (!imageUrl.isNullOrBlank()) imageByUrl[url] = imageUrl
                },
                onFailure = {
                    // Transient (offline, timeout, 5xx): leave it unmarked for a later refresh.
                },
            )
        }
        if (imageByUrl.isEmpty() && attemptedUrls.isEmpty()) {
            return ThumbnailLookupResult(articles, emptySet())
        }

        val enriched =
            articles.map { article ->
                val imageUrl = article.url?.let(imageByUrl::get)
                if (imageUrl == null) article else article.copy(imageUrl = imageUrl)
            }
        return ThumbnailLookupResult(enriched, attemptedUrls)
    }

    /** Caps how many article pages one refresh may fetch for preview images. */
    private class ImageLookupBudget(private var remaining: Int) {
        fun tryConsume(): Boolean {
            if (remaining <= 0) return false
            remaining--
            return true
        }
    }

    private data class ThumbnailLookupResult(
        val articles: List<Article>,
        /** URLs whose page was fetched successfully, whether or not it had an image. */
        val attemptedUrls: Set<String>,
    )

    private suspend fun downloadFeedImages(
        articles: List<Article>,
        existingByUrl: Map<String?, ArticleEntity>,
    ): Map<String, String> {
        // The name is derived from the URL, so items that share a banner (or the same item on every
        // refresh) reuse one file instead of storing a copy each time.
        val requests =
            articles
                .filter { article ->
                    !article.imageUrl.isNullOrBlank() && existingByUrl[article.url]?.localImageUrl == null
                }
                .mapNotNull { article ->
                    article.imageUrl?.let { imageUrl -> article.id to imageUrl }
                }
        if (requests.isEmpty()) return emptyMap()

        // One download per distinct file name: two items can share a banner, and the file name is
        // derived from the URL, so they must not race to write the same path.
        val imageUrlByFileName =
            requests
                .map { (_, url) -> url }
                .distinct()
                .associateBy { url -> ImageFileNames.forUrl(url) }

        return coroutineScope {
            val semaphore = Semaphore(MAX_CONCURRENT_IMAGE_DOWNLOADS)
            val downloadedByFileName =
                imageUrlByFileName
                    .map { (fileName, url) ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                fileName to imageDataSource.downloadAndSaveImage(url, fileName)
                            }
                        }
                    }.awaitAll()
                    .mapNotNull { (fileName, path) -> path?.let { fileName to it } }
                    .toMap()

            requests
                .mapNotNull { (id, url) ->
                    val path = downloadedByFileName[ImageFileNames.forUrl(url)]
                    path?.let { id to it }
                }
                .toMap()
        }
    }

    override suspend fun updateFeed(feed: FeedEntity) {
        feedDao.updateFeed(feed)
    }

    override suspend fun deleteAllFeeds() {
        feedDao.deleteAllFeeds()
        articleDao.deleteAllArticlesFromFeeds()
        pruneOrphanedImages()
    }

    /** Reclaims thumbnails no remaining article points at, mirroring `ArticleRepositoryImpl`. */
    private suspend fun pruneOrphanedImages() {
        imageDataSource.pruneUnreferenced(articleDao.getAllLocalImageUrls().toSet())
    }

    private suspend fun checkConnection(): Result<Unit> {
        if (!networkMonitor.isOnline()) {
            return Result.failure(NarraError.Network.NoConnection())
        }

        val wifiOnly = downloadSettingsManager.downloadOverWifiOnly.first()
        if (wifiOnly && !networkMonitor.isOnWifi()) {
            return Result.failure(NarraError.Network.WifiRequired())
        }

        return Result.success(Unit)
    }
}
