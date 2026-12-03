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
package com.mienaiknife.narra.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class DateUtilsTest {
    @Test
    fun `formatPublishedDate handles null or blank`() {
        // Cast because the timestamp overload makes a bare null call ambiguous.
        assertNull(DateUtils.formatPublishedDate(null as String?))
        assertNull(DateUtils.formatPublishedDate(""))
        assertNull(DateUtils.formatPublishedDate("  "))
        assertNull(DateUtils.formatPublishedDate(null as Long?))
    }

    @Test
    fun `formatPublishedDate handles current year`() {
        val currentYear = LocalDate.now().year
        val dateString = "$currentYear-05-21"
        val formatted = DateUtils.formatPublishedDate(dateString)
        assertEquals("May 21", formatted)
    }

    @Test
    fun `formatPublishedDate handles different year`() {
        val dateString = "2023-05-21"
        val formatted = DateUtils.formatPublishedDate(dateString)
        assertEquals("May 21, 2023", formatted)
    }

    @Test
    fun `formatPublishedDate formats a timestamp in the current year without the year`() {
        // Built in the system zone so the expectation holds on any machine.
        val timestamp = LocalDate
            .now()
            .withMonth(5)
            .withDayOfMonth(21)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        assertEquals("May 21", DateUtils.formatPublishedDate(timestamp))
    }

    @Test
    fun `formatPublishedDate formats a timestamp from another year with the year`() {
        val timestamp = LocalDate
            .of(2023, 5, 21)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        assertEquals("May 21, 2023", DateUtils.formatPublishedDate(timestamp))
    }

    @Test
    fun `formatPublishedDate timestamp overload matches the string overload for RFC 1123`() {
        // Built in the system zone so both overloads describe the same local day everywhere, then
        // rendered as the RFC 1123 header value a feed publishes.
        val zoned = LocalDate.of(2025, 5, 21).atStartOfDay(ZoneId.systemDefault())
        val rfc1123 = DateTimeFormatter.RFC_1123_DATE_TIME.format(zoned)

        assertEquals(
            DateUtils.formatPublishedDate(rfc1123),
            DateUtils.formatPublishedDate(zoned.toInstant().toEpochMilli()),
        )
    }

    @Test
    fun `parseToTimestamp handles various formats`() {
        // ISO Date Time
        val timestamp = DateUtils.parseToTimestamp("2025-05-21T10:00:00Z")
        assertTrue(timestamp!! > 0)

        // RFC 1123
        val timestampRfc = DateUtils.parseToTimestamp("Wed, 21 May 2025 10:00:00 GMT")
        assertEquals(timestamp, timestampRfc)

        // Simple date
        val timestampSimple = DateUtils.parseToTimestamp("2025-05-21")
        assertTrue(timestampSimple!! > 0)
    }

    @Test
    fun `formatElapsedTime formats correctly`() {
        // Less than an hour
        assertEquals("0:05", DateUtils.formatElapsedTime(5 * 1000))
        assertEquals("1:30", DateUtils.formatElapsedTime(90 * 1000))

        // More than an hour
        assertEquals("1:00:00", DateUtils.formatElapsedTime(3600 * 1000))
        assertEquals("1:05:01", DateUtils.formatElapsedTime((3600 + 301) * 1000))
    }

    @Test
    fun `backupFileTimestamp formats sortable zero-padded timestamp`() {
        // Built from the system zone so the expectation holds on any machine.
        val timestamp =
            LocalDate
                .of(2025, 5, 21)
                .atTime(9, 5, 3)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()

        assertEquals("2025-05-21_090503", DateUtils.backupFileTimestamp(timestamp))
    }

    @Test
    fun `estimateReadingTimeMs gives reasonable estimates`() {
        val text = "This is a test with six words."
        // "This", "is", "a", "test", "with", "six", "words." -> 7 words
        // 7 words * 300ms = 2100ms
        assertEquals(2100L, DateUtils.estimateReadingTimeMs(text))

        // Strips HTML
        val htmlText = "<p>This is <b>bold</b> text.</p>"
        // "<p>This is <b>bold</b> text.</p>" -> strips to "This is bold text."
        // "This", "is", "bold", "text." -> 4 words
        // 4 * 300 = 1200ms
        assertEquals(1200L, DateUtils.estimateReadingTimeMs(htmlText))

        // Coerces to at least 1s
        assertEquals(1000L, DateUtils.estimateReadingTimeMs("One"))
    }
}
