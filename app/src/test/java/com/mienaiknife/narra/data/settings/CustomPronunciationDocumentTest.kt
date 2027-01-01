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
package com.mienaiknife.narra.data.settings

import com.mienaiknife.narra.domain.models.CustomPronunciation
import com.mienaiknife.narra.domain.models.PronunciationNotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomPronunciationDocumentTest {
    @Test
    fun `document round trips entries`() {
        val document =
            CustomPronunciationDocument(
                entries =
                listOf(
                    CustomPronunciationEntry(
                        word = "Narra",
                        ipa = "n ˈ ɑː ɹ ə",
                        input = "N AA1 R AH0",
                        notation = PronunciationNotation.ARPABET.storageName,
                    ),
                    CustomPronunciationEntry(
                        word = "tomato",
                        ipa = "t ə m ˈ ɑː t o ʊ",
                        input = "\"t@mA:t@U",
                        notation = PronunciationNotation.XSAMPA.storageName,
                        language = "en-US",
                    ),
                ),
            )

        val decoded = CustomPronunciationDocument.decode(document.encode())

        assertEquals(document, decoded)
    }

    @Test
    fun `default document is current version with no entries`() {
        val document = CustomPronunciationDocument()

        assertEquals(2, document.version)
        assertEquals(CustomPronunciationDocument.CURRENT_VERSION, document.version)
        assertTrue(document.entries.isEmpty())
        assertEquals(document, CustomPronunciationDocument.decode(null))
        assertEquals(document, CustomPronunciationDocument.decode(""))
        assertEquals(document, CustomPronunciationDocument.decode("   "))
    }

    @Test
    fun `decode migrates version one arpabet entries to canonical ipa`() {
        val json =
            """
            {
              "version": 1,
              "entries": [
                {
                  "word": "Narra",
                  "arpabet": "N AA1 R AH0",
                  "language": "en"
                },
                {
                  "word": "Tomato",
                  "arpabet": "T AH0 M EY1 T OW0",
                  "language": "en-GB"
                }
              ]
            }
            """.trimIndent()

        val document = CustomPronunciationDocument.decode(json)

        assertEquals(CustomPronunciationDocument.CURRENT_VERSION, document.version)
        assertEquals(2, document.entries.size)
        val first = document.entries.first()
        assertEquals("Narra", first.word)
        assertEquals("n ˈ ɑː ɹ ə", first.ipa)
        assertEquals("N AA1 R AH0", first.input)
        assertEquals(PronunciationNotation.ARPABET.storageName, first.notation)
        assertEquals("en", first.language)
        assertEquals("en-GB", document.entries[1].language)
    }

    @Test
    fun `decode ignores unknown fields for forward compatibility`() {
        val json =
            """
            {
              "version": 2,
              "entries": [
                {
                  "word": "Narra",
                  "ipa": "n ˈ ɑː ɹ ə",
                  "input": "\"nA:r\\@",
                  "notation": "xsampa",
                  "language": "en",
                  "futureEntryField": true
                }
              ],
              "futureDocumentField": "ignored"
            }
            """.trimIndent()

        val document = CustomPronunciationDocument.decode(json)

        assertEquals(2, document.version)
        assertEquals(1, document.entries.size)
        assertEquals("Narra", document.entries.first().word)
        assertEquals(PronunciationNotation.XSAMPA.storageName, document.entries.first().notation)
    }

    @Test
    fun `corrupt json decodes to an empty document`() {
        assertEquals(
            CustomPronunciationDocument(),
            CustomPronunciationDocument.decode("{ this is not json"),
        )
        assertEquals(
            CustomPronunciationDocument(),
            CustomPronunciationDocument.decode("""{"version":2,"entries":[{"word":"Narra"}]}"""),
        )
    }

    @Test
    fun `entries map to and from the domain model`() {
        val domain =
            CustomPronunciation(
                word = "Custom Word",
                input = "K AH S T AH M W ER D",
                notation = PronunciationNotation.ARPABET,
                ipa = "k ə s t ə m w ˈ ɜː d",
                language = "en",
            )

        val entry = CustomPronunciationEntry.fromDomain(domain)

        assertEquals("Custom Word", entry.word)
        assertEquals("K AH S T AH M W ER D", entry.input)
        assertEquals("arpabet", entry.notation)
        assertEquals("k ə s t ə m w ˈ ɜː d", entry.ipa)
        assertEquals("en", entry.language)
        assertEquals(domain, entry.toDomain())

        val entries = listOf(domain)
        assertEquals(entries, CustomPronunciationDocument.fromDomain(entries).toDomain())
    }

    @Test
    fun `entry language defaults to english`() {
        assertEquals(
            CustomPronunciation.DEFAULT_LANGUAGE,
            CustomPronunciationEntry(
                word = "Narra",
                ipa = "n ˈ ɑː ɹ ə",
                input = "N AA1 R AH0",
                notation = "arpabet",
            ).language,
        )
    }
}
