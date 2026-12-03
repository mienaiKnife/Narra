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

import com.mienaiknife.narra.data.NetworkConstants
import com.mienaiknife.narra.data.local.entities.FeedEntity
import com.mienaiknife.narra.domain.NarraError
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.ui.utils.UrlUtils
import com.mienaiknife.narra.utils.DateUtils
import com.mienaiknife.narra.utils.HtmlUtils
import com.prof18.rssparser.RssParser
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.UUID
import javax.inject.Inject

class RemoteFeedDataSourceImpl
@Inject
constructor(
    private val rssParser: RssParser,
    private val okHttpClient: OkHttpClient,
) : RemoteFeedDataSource {
    override suspend fun fetchFeedMetadata(url: String): Result<FeedEntity> {
        if (!UrlUtils.isPublicUrl(url)) {
            return Result.failure(NarraError.Network.NoConnection())
        }

        return try {
            var targetUrl = url
            var channel =
                try {
                    rssParser.getRssChannel(targetUrl)
                } catch (_: Exception) {
                    null
                }

            if (channel == null) {
                // Try feed discovery
                val doc = fetchDocument(url)
                val feedLink =
                    if (doc != null) {
                        doc
                            .select("link[rel=alternate][type=application/rss+xml]")
                            .attr("abs:href")
                            .ifEmpty {
                                doc.select("link[rel=alternate][type=application/atom+xml]").attr("abs:href")
                            }
                    } else {
                        ""
                    }

                if (feedLink.isNotEmpty() && UrlUtils.isPublicUrl(feedLink)) {
                    targetUrl = feedLink
                    channel = rssParser.getRssChannel(targetUrl)
                }
            }

            if (channel == null) {
                return Result.failure(NarraError.Content.InvalidFeed())
            }

            var imageUrl = channel.image?.url
            val link = channel.link
            var title = HtmlUtils.decodeHtmlEntities(channel.title?.trim()) ?: "Untitled Feed"

            // The site page is fetched at most once and reused for both the title and the icon,
            // instead of one request per lookup.
            var siteDocument: Document? = null

            // If title looks like a URL or a domain name, try to get a better one
            if (UrlUtils.isUrlOrDomainLike(title)) {
                if (link != null && UrlUtils.isPublicUrl(link)) {
                    siteDocument = fetchDocument(link)
                    val siteTitle = siteDocument?.let { HtmlUtils.decodeHtmlEntities(it.title().trim()) }
                    if (!siteTitle.isNullOrEmpty() && !UrlUtils.isUrlOrDomainLike(siteTitle)) {
                        title = siteTitle
                    }
                }
            }

            // Still a URL or domain? Fallback to cleaned domain name if it's a URL
            if (UrlUtils.isUrlOrDomainLike(title) && title.contains("://")) {
                title = UrlUtils.getDomainName(title)
            }

            if (imageUrl == null && link != null && UrlUtils.isPublicUrl(link)) {
                // Reuse the page fetched for the title when there was one.
                val doc = siteDocument ?: fetchDocument(link)

                if (doc != null) {
                    imageUrl = doc.select("link[rel~=(?i)^(shortcut|apple-touch-)?icon]").attr("abs:href")
                    if (imageUrl.isNotEmpty() && !UrlUtils.isPublicUrl(imageUrl)) {
                        imageUrl = null
                    }

                    if (imageUrl.isNullOrEmpty()) {
                        // A `<meta>` element carries its value in `content`, not `href`, so the
                        // previous `abs:href` lookup could never match.
                        imageUrl = doc.select("meta[property=og:image]").attr("abs:content")
                        if (imageUrl.isNotEmpty() && !UrlUtils.isPublicUrl(imageUrl)) {
                            imageUrl = null
                        }
                    }

                    if (imageUrl.isNullOrEmpty()) {
                        imageUrl = null
                    }
                }
            }

            Result.success(
                FeedEntity(
                    url = targetUrl,
                    title = title,
                    description = HtmlUtils.decodeHtmlEntities(channel.description),
                    imageUrl = imageUrl,
                ),
            )
        } catch (e: Exception) {
            Result.failure(NarraError.Unknown(e))
        }
    }

    override suspend fun fetchArticles(feed: FeedEntity): Result<RemoteFeedDataSource.FetchArticlesResult> {
        return try {
            val channel = rssParser.getRssChannel(feed.url)
            val updatedTitle =
                HtmlUtils.decodeHtmlEntities(channel.title?.trim())?.let {
                    if (UrlUtils.isUrlOrDomainLike(it)) {
                        null // Don't use it if it looks like a URL
                    } else {
                        it
                    }
                }

            val articles =
                channel.items.mapNotNull { item ->
                    val url = item.link ?: return@mapNotNull null

                    // Aggressive image extraction
                    val imageUrl =
                        item.image
                            ?: extractImageFromHtml(item.description)
                            ?: extractImageFromHtml(item.content)

                    Article(
                        id = UUID.randomUUID().toString(),
                        title = HtmlUtils.decodeHtmlEntities(item.title) ?: "Untitled",
                        source = if (updatedTitle != null && !UrlUtils.isUrlOrDomainLike(updatedTitle)) updatedTitle else feed.title,
                        content = "", // Content is fetched on demand or from item.content if available
                        publishedAt = item.pubDate,
                        publishedTimestamp = DateUtils.parseToTimestamp(item.pubDate),
                        imageUrl = imageUrl,
                        url = url,
                        feedUrl = feed.url,
                        isFromFeed = true,
                        isInQueue = false,
                    )
                }
            Result.success(RemoteFeedDataSource.FetchArticlesResult(articles, updatedTitle))
        } catch (e: Exception) {
            Result.failure(NarraError.Unknown(e))
        }
    }

    /**
     * Fetches [url] through the app's singleton [OkHttpClient] so this data source shares its
     * connection pool, timeouts and headers with the rest of the app instead of building a second
     * HTTP stack. Returns `null` when the page cannot be fetched; callers treat that as "no
     * metadata available".
     */
    private fun fetchDocument(url: String): Document? = try {
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", NetworkConstants.BROWSER_USER_AGENT)
                .build()
        okHttpClient.newCall(request).execute().use { response ->
            if (response.isSuccessful) Jsoup.parse(response.body.string(), url) else null
        }
    } catch (_: Exception) {
        // Ignore fetching errors; the caller falls back gracefully
        null
    }

    private fun extractImageFromHtml(html: String?): String? {
        if (html.isNullOrBlank()) return null
        return try {
            val doc = Jsoup.parse(html)
            val img = doc.select("img").firstOrNull()
            if (img == null) {
                return null
            }

            val absSrc = img.attr("abs:src")
            val src = img.attr("src")
            val dataSrc = img.attr("data-src")

            val imageUrl =
                absSrc.takeIf { it.isNotBlank() }
                    ?: src.takeIf { it.isNotBlank() }
                    ?: dataSrc.takeIf { it.isNotBlank() }

            if (imageUrl == null) {
                return null
            }

            imageUrl.takeIf { UrlUtils.isPublicUrl(imageUrl) }
        } catch (e: Exception) {
            android.util.Log.e("RemoteFeedDataSource", "Failed to extract image from HTML", e)
            null
        }
    }
}
