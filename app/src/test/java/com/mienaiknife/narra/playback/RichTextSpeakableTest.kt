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

import com.mienaiknife.narra.domain.models.RichText
import com.mienaiknife.narra.domain.models.RichTextSpan
import com.mienaiknife.narra.domain.models.highlightWordRanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RichTextSpeakableTest {
    private val linkToFormat = " link to %s "

    @Test
    fun `simple text remains unchanged`() {
        val text = "Hello World"
        val result = RichText(text).toSpeakableText(linkToFormat)
        assertEquals(text, result.text)
        assertEquals(text.length, result.text.length)
    }

    @Test
    fun `footnotes are replaced by spaces preserving length`() {
        val text = "Text[1] more text"
        val richText = RichText(text, listOf(RichTextSpan(start = 4, end = 7, isFootnote = true)))
        val result = richText.toSpeakableText(linkToFormat)
        assertEquals("Text    more text", result.text)
        assertEquals(text.length, result.text.length)
    }

    @Test
    fun `long URL links are shortened to the domain`() {
        val url = "https://example.com/very/long/path/to/page"
        val text = "Check out $url for more"
        val richText = RichText(text, listOf(RichTextSpan(start = 10, end = 10 + url.length, link = url)))

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Check out  link to example.com  for more", result.text)
        assertFalse(result.text.contains("very"))
        assertFalse(result.text.contains("slash"))
    }

    @Test
    fun `short URL links keep their whole domain`() {
        val url = "https://t.co"
        val text = "See $url"
        val richText = RichText(text, listOf(RichTextSpan(start = 4, end = 4 + url.length, link = url)))

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("See  link to t.co ", result.text)
        assertTrue(result.text.contains("link to t.co"))
    }

    @Test
    fun `plain-text URLs are shortened too`() {
        val text = "Visit https://example.com/a?q=1 now."

        val result = RichText(text).toSpeakableText(linkToFormat)

        assertEquals("Visit  link to example.com  now.", result.text)
        assertFalse(result.text.contains("slash"))
        assertFalse(result.text.contains("q=1"))
    }

    @Test
    fun `bare domains and longer TLDs are shortened`() {
        val text = "See example.com/path and example.info/news."

        val result = RichText(text).toSpeakableText(linkToFormat)

        assertEquals("See  link to example.com  and  link to example.info .", result.text)
        assertFalse(result.text.contains("path"))
        assertFalse(result.text.contains("news"))
    }

    @Test
    fun `file names are not treated as links`() {
        val text = "Open README.md and package.json."

        val result = RichText(text).toSpeakableText(linkToFormat)

        assertEquals(text, result.text)
    }

    @Test
    fun `email links stay readable instead of becoming link announcements`() {
        val email = "admin@example.com"
        val text = "Mail $email"
        val start = text.indexOf(email)
        val richText =
            RichText(
                text,
                listOf(RichTextSpan(start = start, end = start + email.length, link = "mailto:$email")),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals(text, result.text)
        assertFalse(result.text.contains("link to"))
        assertTrue(result.replacements.isEmpty())
    }

    @Test
    fun `email link text is not shortened even when the destination is a web page`() {
        val email = "first.last@example.co.uk"
        val text = "Contact $email"
        val start = text.indexOf(email)
        val richText =
            RichText(
                text,
                listOf(RichTextSpan(start = start, end = start + email.length, link = "https://example.co.uk/contact")),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals(text, result.text)
    }

    @Test
    fun `plain-text email addresses are left alone`() {
        val text = "Write to admin@example.com or admin@example.org."

        val result = RichText(text).toSpeakableText(linkToFormat)

        assertEquals(text, result.text)
    }

    @Test
    fun `scheme-less link destinations strip their path`() {
        val visible = "example.com/path"
        val text = "Docs at $visible"
        val start = text.indexOf(visible)
        val richText =
            RichText(
                text,
                listOf(RichTextSpan(start = start, end = start + visible.length, link = visible)),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Docs at  link to example.com ", result.text)
    }

    @Test
    fun `bare-domain link text is shortened when it matches the destination`() {
        val visible = "example.com"
        val text = "Go to $visible"
        val start = text.indexOf(visible)
        val richText =
            RichText(
                text,
                listOf(
                    RichTextSpan(
                        start = start,
                        end = start + visible.length,
                        link = "https://$visible/docs",
                    ),
                ),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Go to  link to example.com ", result.text)
    }

    @Test
    fun `file-name link text stays descriptive`() {
        val visible = "README.md"
        val text = "Open $visible"
        val start = text.indexOf(visible)
        val richText =
            RichText(
                text,
                listOf(
                    RichTextSpan(
                        start = start,
                        end = start + visible.length,
                        link = "https://github.com/example/project/blob/main/$visible",
                    ),
                ),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals(text, result.text)
    }

    @Test
    fun `descriptive link text remains unchanged`() {
        val linkText = "Click here"
        val text = "Please $linkText"
        val richText =
            RichText(
                text,
                listOf(RichTextSpan(start = 7, end = 7 + linkText.length, link = "https://example.com")),
            )

        val result = richText.toSpeakableText(linkToFormat)
        assertEquals(text, result.text)
        assertEquals(text.length, result.text.length)
    }

    @Test
    fun `disabling shortening leaves URLs alone`() {
        val text = "See https://example.com/very/long/path"

        val result = RichText(text).toSpeakableText(linkToFormat, shortenLinks = false)

        assertEquals(text, result.text)
    }

    @Test
    fun `multiple annotations are handled correctly`() {
        val url = "https://example.com/long"
        val text = "Text[1] and $url"
        val richText =
            RichText(
                text,
                listOf(
                    RichTextSpan(start = 4, end = 7, isFootnote = true),
                    RichTextSpan(start = 12, end = 12 + url.length, link = url),
                ),
            )

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Text    and  link to example.com ", result.text)
    }

    @Test
    fun `shortened links map back into the original URL`() {
        val url = "https://example.com/very/long/path"
        val text = "Read $url now"
        val start = text.indexOf(url)
        val richText = RichText(text, listOf(RichTextSpan(start = start, end = start + url.length, link = url)))

        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Read  link to example.com  now", result.text)
        for (index in result.text.indices) {
            assertTrue(
                "TTS index $index maps outside the original text",
                result.mapTtsToOriginal(index) in text.indices,
            )
        }

        val hostStart = result.text.indexOf("example.com")
        val hostEnd = hostStart + "example.com".length
        assertTrue(result.mapTtsToOriginal(hostStart) >= start)
        assertTrue(result.mapTtsToOriginal(hostEnd) <= start + url.length)
    }

    @Test
    fun `every word spoken from a shortened URL highlights the whole URL`() {
        val url = "https://example.com/very/long/path"
        val text = "Read $url now"
        val urlStart = text.indexOf(url)
        val richText = RichText(text, listOf(RichTextSpan(start = urlStart, end = urlStart + url.length, link = url)))
        val result = richText.toSpeakableText(linkToFormat)

        val announcement = result.replacements.single().ttsRange
        val expected = urlStart until urlStart + url.length
        for (word in result.text.substring(announcement).highlightWordRanges()) {
            assertEquals(
                "Word '${result.text.substring(announcement.first + word.first, announcement.first + word.last + 1)}' " +
                    "should highlight the whole URL",
                expected,
                result.mapTtsRangeToOriginal(announcement.first + word.first, announcement.first + word.last + 1),
            )
        }

        // Words before and after the URL keep their normal one-to-one highlight.
        val readEnd = "Read".length
        assertEquals(0 until readEnd, result.mapTtsRangeToOriginal(0, readEnd))
        val nowStart = text.indexOf("now")
        val nowTtsStart = result.text.indexOf("now")
        assertEquals(
            nowStart until nowStart + "now".length,
            result.mapTtsRangeToOriginal(nowTtsStart, nowTtsStart + "now".length),
        )
    }

    @Test
    fun `a short URL still highlights the whole URL when the announcement is longer`() {
        val url = "https://t.co"
        val text = "See $url"
        val urlStart = text.indexOf(url)
        val richText = RichText(text, listOf(RichTextSpan(start = urlStart, end = urlStart + url.length, link = url)))
        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("See  link to t.co ", result.text)
        val announcement = result.replacements.single().ttsRange
        assertTrue("announcement should be longer than the URL", announcement.last - announcement.first + 1 > url.length)
        val expected = urlStart until urlStart + url.length
        for (word in result.text.substring(announcement).highlightWordRanges()) {
            assertEquals(
                expected,
                result.mapTtsRangeToOriginal(announcement.first + word.first, announcement.first + word.last + 1),
            )
        }
    }

    @Test
    fun `normal text and footnotes keep character-for-character highlighting`() {
        val text = "Text[1] more text"
        val richText = RichText(text, listOf(RichTextSpan(start = 4, end = 7, isFootnote = true)))
        val result = richText.toSpeakableText(linkToFormat)

        assertEquals("Text    more text", result.text)
        assertTrue(result.replacements.isEmpty())
        val moreStart = result.text.indexOf("more")
        assertEquals(moreStart until moreStart + "more".length, result.mapTtsRangeToOriginal(moreStart, moreStart + "more".length))
    }
}
