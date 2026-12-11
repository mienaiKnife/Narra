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
package com.mienaiknife.narra.data.parsing

import com.mienaiknife.narra.ui.utils.UrlUtils
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.nodes.Document
import java.net.URI

/** Publication date (raw string) and preview image found on an article page. */
data class ArticleMetadata(
    val publishedAt: String?,
    val imageUrl: String?,
)

/**
 * Reads article metadata from a page that is already parsed. Shared by the full web-article fetch
 * ([com.mienaiknife.narra.data.remote.WebDataSourceImpl]) and the lightweight preview-image lookup
 * used during feed refresh, so both resolve the same sources in the same order.
 *
 * JSON-LD is read first because it usually carries the canonical image, with OpenGraph/Twitter
 * meta tags as the fallback. Relative values are resolved against the page's base URI since some
 * sites publish `content="/uploads/cover.jpg"`. The result is discarded when it is not a public
 * URL, which keeps a hostile page from pointing the image downloader at localhost.
 */
object ArticleMetadataExtractor {
    private val JSON_LD_DATE_KEYS = listOf("datePublished", "dateCreated", "uploadDate")
    private val JSON_LD_IMAGE_KEYS = listOf("image", "thumbnailUrl")

    /** Image keys inside a JSON-LD image object (`ImageObject`). */
    private val JSON_LD_IMAGE_URL_KEYS = listOf("url", "contentUrl", "@id")

    private val IMAGE_META_SELECTORS =
        listOf(
            "meta[property=og:image:secure_url]",
            "meta[property=og:image]",
            "meta[name=twitter:image]",
            "meta[property=og:image:url]",
        )

    fun extract(doc: Document): ArticleMetadata {
        val jsonLd = extractJsonLdMetadata(doc)
        return ArticleMetadata(
            publishedAt = jsonLd.date ?: extractPublishedDate(doc),
            imageUrl = (jsonLd.image ?: extractImageUrl(doc))?.takeIf(UrlUtils::isPublicUrl),
        )
    }

    fun extractImageUrl(doc: Document): String? {
        val metaImage =
            IMAGE_META_SELECTORS.firstNotNullOfOrNull { selector ->
                doc.selectFirst(selector)?.let { element -> absoluteAttribute(element.attr("content"), doc) }
            }
        if (metaImage != null) return metaImage

        return doc.selectFirst("link[rel=image_src]")
            ?.attr("href")
            ?.takeIf { it.isNotBlank() }
            ?.let { absoluteAttribute(it, doc) }
    }

    fun extractPublishedDate(doc: Document): String? {
        // Meta-tag fallback: JSON-LD is read once in extract().
        return doc.select("meta[property=article:published_time]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=publish-date]").attr("content").ifEmpty { null }
            ?: doc.select("meta[property=og:pubdate]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=pubdate]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=date]").attr("content").ifEmpty { null }
            // Specific Substack meta tag
            ?: doc.select("meta[property=og:article:published_time]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=dc.date]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=dc.date.issued]").attr("content").ifEmpty { null }
            ?: doc.select("meta[name=dcterms.created]").attr("content").ifEmpty { null }
            ?: doc.select("time[itemprop=datePublished]").attr("datetime").ifEmpty { null }
            ?: doc
                .select("time[datetime]")
                .firstOrNull()
                ?.attr("datetime")
                ?.ifEmpty { null }
    }

    private data class JsonLdMetadata(
        val date: String? = null,
        val image: String? = null,
    )

    /** Single pass over the JSON-LD blocks; both the date and the image lookups use the result. */
    private fun extractJsonLdMetadata(doc: Document): JsonLdMetadata {
        var date: String? = null
        var image: String? = null
        for (tag in doc.select("script[type=application/ld+json]")) {
            val json = parseJsonLd(tag.data()) ?: continue
            if (date == null) date = findFirstStringValue(json, JSON_LD_DATE_KEYS)
            if (image == null) {
                image = findFirstImageValue(json, JSON_LD_IMAGE_KEYS)
                    ?.let { resolveUrl(it, doc) }
            }
            if (date != null && image != null) break
        }
        return JsonLdMetadata(date, image)
    }

    private fun parseJsonLd(script: String): JsonElement? = try {
        Json.parseToJsonElement(script)
    } catch (_: Exception) {
        // Ignore malformed JSON-LD
        null
    }

    private fun findFirstStringValue(
        element: JsonElement,
        keys: List<String>,
    ): String? = keys.firstNotNullOfOrNull { key -> findStringValue(element, key) }

    private fun findStringValue(
        element: JsonElement,
        key: String,
    ): String? = when (element) {
        is JsonObject ->
            (element[key] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.takeIf { it.isNotBlank() }
                ?: element.values.firstNotNullOfOrNull { findStringValue(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findStringValue(it, key) }
        else -> null
    }

    private fun findFirstImageValue(
        element: JsonElement,
        keys: List<String>,
    ): String? = keys.firstNotNullOfOrNull { key -> findImageValue(element, key) }

    private fun findImageValue(
        element: JsonElement,
        key: String,
    ): String? = when (element) {
        is JsonObject ->
            element[key]?.let { value -> imageValue(value) }
                ?: element.values.firstNotNullOfOrNull { findImageValue(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findImageValue(it, key) }
        else -> null
    }

    /**
     * A JSON-LD `image` can be a plain string, an array, or an `ImageObject` whose URL lives in
     * `url`/`contentUrl`. Older parsing only accepted plain strings and silently dropped the rest.
     */
    private fun imageValue(element: JsonElement): String? = when (element) {
        is JsonPrimitive -> element.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        is JsonArray -> element.firstNotNullOfOrNull { imageValue(it) }
        is JsonObject ->
            JSON_LD_IMAGE_URL_KEYS.firstNotNullOfOrNull { key ->
                element[key]?.let { imageValue(it) }
            }
    }

    private fun resolveUrl(url: String, doc: Document): String = try {
        val base = doc.location()
        if (base.isNullOrBlank()) url else URI(base).resolve(url).toString()
    } catch (_: Exception) {
        url
    }

    /**
     * Jsoup's `abs:`-prefixed attribute lookup resolves against the document's base URI. Without a
     * base URI (unit tests, fragments) the raw value is returned instead of being dropped.
     */
    private fun absoluteAttribute(value: String, doc: Document): String? {
        if (value.isBlank()) return null
        return try {
            doc.baseUri().takeIf { it.isNotBlank() }?.let { URI(it).resolve(value).toString() } ?: value
        } catch (_: Exception) {
            value
        }
    }
}
