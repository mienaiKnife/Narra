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

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleMetadataExtractorTest {
    private fun doc(
        head: String,
        baseUrl: String = "https://example.com/articles/1",
    ): Document = Jsoup.parse("<html><head>$head</head><body></body></html>", baseUrl)

    @Test
    fun `og_image is used when present`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc("""<meta property="og:image" content="https://example.com/cover.jpg">"""),
            )

        assertEquals("https://example.com/cover.jpg", metadata.imageUrl)
    }

    @Test
    fun `author meta is never treated as an image`() {
        val metadata = ArticleMetadataExtractor.extract(doc("""<meta name="author" content="Jane Doe">"""))

        assertNull(metadata.imageUrl)
    }

    @Test
    fun `relative og_image is resolved against the page`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc("""<meta property="og:image" content="/images/cover.jpg">"""),
            )

        assertEquals("https://example.com/images/cover.jpg", metadata.imageUrl)
    }

    @Test
    fun `twitter image is the fallback when og_image is absent`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc("""<meta name="twitter:image" content="https://cdn.example.com/twitter.jpg">"""),
            )

        assertEquals("https://cdn.example.com/twitter.jpg", metadata.imageUrl)
    }

    @Test
    fun `json_ld string image is read`() {
        val metadata = ArticleMetadataExtractor.extract(doc(jsonLd("""{"image": "https://cdn.example.com/a.jpg"}""")))

        assertEquals("https://cdn.example.com/a.jpg", metadata.imageUrl)
    }

    @Test
    fun `json_ld ImageObject image is read`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc(jsonLd("""{"image": {"@type": "ImageObject", "url": "https://cdn.example.com/object.jpg"}}""")),
            )

        assertEquals("https://cdn.example.com/object.jpg", metadata.imageUrl)
    }

    @Test
    fun `json_ld image array is read`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc(jsonLd("""{"image": ["https://cdn.example.com/first.jpg", "https://cdn.example.com/second.jpg"]}""")),
            )

        assertEquals("https://cdn.example.com/first.jpg", metadata.imageUrl)
    }

    @Test
    fun `relative json_ld image is resolved against the page`() {
        val metadata = ArticleMetadataExtractor.extract(doc(jsonLd("""{"image": "/uploads/cover.jpg"}""")))

        assertEquals("https://example.com/uploads/cover.jpg", metadata.imageUrl)
    }

    @Test
    fun `non-public image URL is rejected`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc("""<meta property="og:image" content="http://127.0.0.1/private.png">"""),
            )

        assertNull(metadata.imageUrl)
    }

    @Test
    fun `json_ld date is preferred over meta fallbacks`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc(
                    jsonLd("""{"datePublished": "2020-01-02T03:04:05Z"}""") +
                        """<meta property="article:published_time" content="1999-09-09">""",
                ),
            )

        assertEquals("2020-01-02T03:04:05Z", metadata.publishedAt)
    }

    @Test
    fun `meta published time is used when json_ld has no date`() {
        val metadata =
            ArticleMetadataExtractor.extract(
                doc("""<meta property="article:published_time" content="2021-02-03T04:05:06Z">"""),
            )

        assertEquals("2021-02-03T04:05:06Z", metadata.publishedAt)
    }

    private fun jsonLd(json: String): String = """<script type="application/ld+json">$json</script>"""
}
