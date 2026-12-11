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
import com.mienaiknife.narra.data.parsing.ArticleMetadataExtractor
import com.mienaiknife.narra.domain.models.Article
import com.mienaiknife.narra.ui.utils.UrlUtils
import com.mienaiknife.narra.utils.DateUtils
import com.mienaiknife.narra.utils.HtmlUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.Readability4J
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.UUID
import javax.inject.Inject

class WebDataSourceImpl
@Inject
constructor(
    private val okHttpClient: OkHttpClient,
) : WebDataSource {
    private companion object {
        /** Elements that pre-cleaning must never remove, even when they match a junk selector. */
        val STRUCTURAL_TAGS = setOf("body", "html", "article", "main")

        val JUNK_SELECTORS =
            listOf(
                "nav",
                "footer",
                "aside",
                "script",
                "style",
                "noscript",
                "iframe",
                "form",
                ".social",
                ".share",
                ".ad-",
                ".banner",
                ".related",
                ".recommend",
                ".comment",
                "#social",
                "#share",
                "#ad-",
                "#banner",
                "#related",
                "#recommend",
                "#comment",
                "[class*=social]",
                "[class*=share]",
                "[class*=related]",
                "[class*=recommend]",
                "[id*=social]",
                "[id*=share]",
                "[id*=related]",
                "[id*=recommend]",
            )

        /**
         * The same selectors as one group: Jsoup evaluates a comma-separated group in a single
         * pass, instead of one full document scan per selector.
         */
        val JUNK_SELECTOR = JUNK_SELECTORS.joinToString(", ")
    }

    override suspend fun downloadArticle(url: String): Result<Article> {
        if (!UrlUtils.isPublicUrl(url)) {
            return Result.failure(
                com.mienaiknife.narra.domain.NarraError.Network
                    .NoConnection(),
            )
        }

        return withContext(Dispatchers.IO) {
            try {
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header(
                            "User-Agent",
                            NetworkConstants.BROWSER_USER_AGENT,
                        ).apply {
                            // Some sites reject requests that arrive without a Referer. Send the
                            // article's own origin so no other host learns what is being read.
                            UrlUtils.originOf(url)?.let { header("Referer", it) }
                        }.build()

                val html =
                    okHttpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            return@withContext Result.failure(
                                com.mienaiknife.narra.domain.NarraError.Network
                                    .ServerError(response.code, response.message),
                            )
                        }

                        response.body.string()
                    }
                val doc = Jsoup.parse(html, url)

                // Read metadata before preCleanDocument strips <script> tags, which carry the
                // JSON-LD block used as the primary source for dates and images.
                val metadata = ArticleMetadataExtractor.extract(doc)
                val publishedAt = metadata.publishedAt
                val imageUrl = metadata.imageUrl

                preCleanDocument(doc)

                // The Document overload parses the HTML once; the String overload would serialize
                // the whole DOM again and re-parse it inside Readability4J.
                val readability4J = Readability4J(url, doc)
                val parsedArticle = readability4J.parse()

                if (parsedArticle.content == null) {
                    return@withContext Result.failure(
                        com.mienaiknife.narra.domain.NarraError.Content
                            .ParsingFailed(),
                    )
                }

                val article =
                    Article(
                        id = UUID.randomUUID().toString(),
                        title = HtmlUtils.decodeHtmlEntities((parsedArticle.title ?: doc.title()))?.ifEmpty { "Untitled" } ?: "Untitled",
                        source =
                        doc.location().let {
                            try {
                                java.net.URL(it).host
                            } catch (_: Exception) {
                                null
                            }
                        } ?: "Web",
                        content = parsedArticle.content ?: "",
                        publishedAt = publishedAt,
                        publishedTimestamp = DateUtils.parseToTimestamp(publishedAt),
                        imageUrl = imageUrl,
                        url = url,
                        feedUrl = null,
                        duration = DateUtils.estimateReadingTimeMs(parsedArticle.content),
                        isInQueue = true,
                    )

                Result.success(article)
            } catch (_: java.net.SocketTimeoutException) {
                Result.failure(
                    com.mienaiknife.narra.domain.NarraError.Network
                        .Timeout(),
                )
            } catch (e: Exception) {
                Result.failure(
                    com.mienaiknife.narra.domain.NarraError
                        .Unknown(e),
                )
            }
        }
    }

    private fun preCleanDocument(doc: Document) {
        // Remove junk before converting SVGs: nav/footer/social icons are the bulk of the inline
        // SVGs on a page, so Base64-encoding them first would be work done on discarded nodes.
        doc.select(JUNK_SELECTOR).forEach { element ->
            // Don't remove high-level structural tags even if they match a junk selector
            if (element.tagName() !in STRUCTURAL_TAGS) {
                element.remove()
            }
        }

        // Protect the surviving inline SVGs by converting them to img tags with data URIs
        // Readability strips <svg> but preserves <img>
        doc.select("svg").forEach { svg ->
            val svgHtml = svg.outerHtml()
            val base64 = java.util.Base64.getEncoder().encodeToString(svgHtml.toByteArray())
            val dataUri = "data:image/svg+xml;base64,$base64"

            val img = doc.createElement("img")
            img.attr("src", dataUri)

            // Try to find alt text in parent or svg itself
            val alt = svg.attr("alt").ifEmpty {
                svg.parent()?.takeIf { it.tagName() == "span" }?.attr("alt")
            }?.ifEmpty { null }

            if (alt != null) {
                img.attr("alt", alt)
            }

            svg.replaceWith(img)
        }
    }
}
