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
package com.mienaiknife.narra.tts.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextNormalizerTest {

    private fun normalized(input: String): String = SpeechTextNormalizer.normalize(input).text

    @Test
    fun `slices keep the original paragraph offsets`() {
        val speech = SpeechTextNormalizer.normalize("April 23")
        assertEquals("April twenty-third", speech.text)

        val slice = speech.slice(6..17)
        assertEquals("twenty-third", slice.text)
        assertEquals(6..7, slice.sourceRange(0, slice.text.length))
    }

    @Test
    fun `plain prose is unchanged`() {
        val text = "Mei or, the Models Engineering Index calculates language models' performance."
        assertEquals(text, normalized(text))
    }

    @Test
    fun `small integers become words`() {
        assertEquals("Scores changed by three points.", normalized("Scores changed by 3 points."))
        assertEquals("There are zero apples.", normalized("There are 0 apples."))
        assertEquals("He is nineteen.", normalized("He is 19."))
        assertEquals("twenty-one", normalized("21"))
    }

    @Test
    fun `formatted numbers stay cardinals`() {
        assertEquals("one thousand", normalized("1,000"))
        assertEquals("one million", normalized("1,000,000"))
        assertEquals("one hundred thousand", normalized("100,000"))
        assertEquals("four thousand one hundred", normalized("4,100"))
        // A thousands separator is never read as a year.
        assertEquals("one thousand nine hundred sixty-eight", normalized("1,968"))
    }

    @Test
    fun `long unformatted digit strings are read digit by digit`() {
        assertEquals("one two zero three eight two", normalized("120382"))
        assertEquals("one one nine zero zero", normalized("11900"))
        assertEquals("forty-one", normalized("41"))
    }

    @Test
    fun `decimals use point`() {
        assertEquals("four point one", normalized("4.1"))
        assertEquals("three point one four", normalized("3.14"))
    }

    @Test
    fun `percentages and currency`() {
        assertEquals("five percent", normalized("5%"))
        assertEquals("five dollars", normalized("$5"))
        assertEquals("one dollar", normalized("$1"))
        assertEquals("two point five dollars", normalized("$2.50"))
        assertEquals("twelve percent", normalized("12%"))
    }

    @Test
    fun `currency magnitudes read as thousands millions and billions of dollars`() {
        assertEquals("five hundred thousand dollars", normalized("$500k"))
        assertEquals("five hundred thousand dollars", normalized("$500K"))
        assertEquals("one thousand dollars", normalized("$1k"))
        assertEquals("one point five thousand dollars", normalized("$1.5k"))
        assertEquals("five thousand dollars", normalized("$5 thousand"))
        assertEquals("two million dollars", normalized("$2 million"))
        assertEquals("one million dollars", normalized("$1million"))
        assertEquals("two point five million dollars", normalized("$2.5 million"))
        assertEquals("two billion dollars", normalized("$2 billion"))
        assertEquals("one trillion dollars", normalized("$1 trillion"))
        // A magnitude no longer leaves a stray word behind the amount.
        assertEquals("one million dollars in sales.", normalized("$1 million in sales."))
    }

    @Test
    fun `ordinals`() {
        assertEquals("first", normalized("1st"))
        assertEquals("second", normalized("2nd"))
        assertEquals("third", normalized("3rd"))
        assertEquals("fourth", normalized("4th"))
        assertEquals("twelfth", normalized("12th"))
        assertEquals("twentieth", normalized("20th"))
        assertEquals("twenty-first", normalized("21st"))
        assertEquals("thirty-second", normalized("32nd"))
        assertEquals("one hundredth", normalized("100th"))
    }

    @Test
    fun `ampersands and bullets are speech friendly`() {
        assertEquals("Rock and Roll", normalized("Rock & Roll"))
        assertEquals(" CVE entry", normalized("• CVE entry"))
    }

    @Test
    fun `em dashes become pauses instead of being dropped`() {
        assertEquals("Mei, or, the Models Engineering Index", normalized("Mei—or, the Models Engineering Index"))
        assertEquals("a, b", normalized("a – b"))
    }

    @Test
    fun `ellipses collapse to a single period`() {
        assertEquals("Wait. what?", normalized("Wait... what?"))
        assertEquals("Wait. what?", normalized("Wait… what?"))
        assertEquals("Wait. what?", normalized("Wait.. what?"))
        assertEquals("Wait. what?", normalized("Wait. . . what?"))
        assertEquals("I don't know.", normalized("I don't know..."))
    }

    @Test
    fun `repeated sentence punctuation collapses to one mark`() {
        assertEquals("Wait? what?", normalized("Wait?! what?"))
        assertEquals("Really! I mean it.", normalized("Really!!! I mean it."))
        assertEquals("What? yes.", normalized("What?? yes."))
        assertEquals("Sure! What?", normalized("Sure!! What?!"))
    }

    @Test
    fun `single periods and abbreviations are preserved`() {
        // A dotted initialism is joined: the native frontend ends a sentence at each period, so
        // "U.S." was synthesized as "U." + "S." with a pause between them.
        assertEquals("US policy.", normalized("U.S. policy."))
        assertEquals("three point one four", normalized("3.14"))
        assertEquals("Mr. Smith arrived.", normalized("Mr. Smith arrived."))
    }

    @Test
    fun `latin abbreviations are spoken out`() {
        // "e.g." was split at its periods and heard as "ee, gee,".
        assertEquals(
            "pictograms ( for example, a hazard symbol ) are used.",
            normalized("pictograms (e.g., a hazard symbol) are used."),
        )
        assertEquals("Symbols ( that is, letters ) matter.", normalized("Symbols (i.e., letters) matter."))
        assertEquals("Use for example sparingly.", normalized("Use E.G. sparingly."))
    }

    @Test
    fun `dotted initialisms are joined and keep their accents`() {
        assertEquals("the UK and the USA signed.", normalized("the U.K. and the U.S.A. signed."))
        assertEquals("at nine am and five pm", normalized("at 9 a.m. and 5 p.m."))
        assertEquals("a PhD thesis", normalized("a Ph.D. thesis"))
        // A genuine sentence break is never joined: whitespace separates the periods.
        assertEquals("Wait. What. No.", normalized("Wait. What. No."))
    }

    @Test
    fun `typographic apostrophes keep contractions intact`() {
        // The pronunciation lexicon keys contractions with U+0027; a curly apostrophe makes the
        // native frontend split them ("I’m" -> "I" + "m", heard as "I em").
        assertEquals(
            "I'm sure it's John's.",
            normalized("I’m sure it’s John’s."),
        )
        assertEquals(
            "I've and I'll and we're and don't",
            normalized("I’ve and I’ll and we’re and don’t"),
        )
        assertEquals("'quoted'", normalized("‘quoted’"))
    }

    @Test
    fun `apostrophe normalization keeps source offsets`() {
        val original = "I’ve seen it."
        val speech = SpeechTextNormalizer.normalize(original)

        assertEquals("I've seen it.", speech.text)
        val range = speech.sourceRange(0, 4)!!
        assertEquals("I’ve", original.substring(range.first, range.last + 1))
    }

    @Test
    fun `identifiers keep their letters separate from numbers`() {
        assertEquals("v zero point one", normalized("v0.1"))
        assertEquals("H two O", normalized("H2O"))
        assertEquals("mp three", normalized("mp3"))
    }

    @Test
    fun `numeric ranges read as to`() {
        // Both ends fall in the year window, so they read as years rather than cardinals.
        assertEquals("nineteen ninety to two thousand", normalized("1990-2000"))
        assertEquals("two to three", normalized("2-3"))
    }

    @Test
    fun `hyphenated identifiers are separated from their number`() {
        // A four-digit year after a prefix still reads as a year: "CVE-2026" -> "CVE twenty twenty-six".
        assertEquals("CVE twenty twenty-six", normalized("CVE-2026"))
        assertEquals("twenty-six", normalized("twenty-six"))
    }

    @Test
    fun `negative numbers keep their sign`() {
        assertEquals("minus five", normalized("-5"))
        assertEquals("a minus five variance", normalized("a -5 variance"))
    }

    @Test
    fun `source mapping points back into the original text`() {
        val original = "There are 2026 models in 4.1 seconds."
        val speech = SpeechTextNormalizer.normalize(original)

        assertEquals(
            "There are twenty twenty-six models in four point one seconds.",
            speech.text,
        )

        // "twenty" is the first synthesized word of the year, so it maps inside "2026".
        val twentyStart = speech.text.indexOf("twenty")
        val twentyRange = speech.sourceRange(twentyStart, twentyStart + 6)
        assertNotNull(twentyRange)
        assertTrue(twentyRange!!.first >= original.indexOf("2026"))
        assertTrue(twentyRange.last < original.indexOf("2026") + 4)

        // Words that were not rewritten map to the same characters in the original.
        val modelsStart = speech.text.indexOf("models")
        val modelsRange = speech.sourceRange(modelsStart, modelsStart + 6)!!
        assertEquals(original.substring(modelsRange.first, modelsRange.last + 1), "models")
    }

    @Test
    fun `punctuation the native tokenizer cannot strip is separated from words`() {
        // The native frontend splits on whitespace and strips only , . ! ? ; : — any other mark
        // attached to a word becomes part of the lookup key and the word is dropped
        // ("OOV word skipped: '(or'"). A space on both sides keeps the word readable.
        assertEquals(
            "by means of sight ( or, in some cases, touch ).",
            normalized("by means of sight (or, in some cases, touch)."),
        )
        assertEquals(
            "The ability to read ( and write ) is called literacy.",
            normalized("The ability to read (and write) is called literacy."),
        )
        assertEquals(
            "orthography ( spelling ), punctuation",
            normalized("orthography (spelling), punctuation"),
        )
    }

    @Test
    fun `quotes and brackets around words are separated`() {
        assertEquals(
            "said \" One must first be able to read \".",
            normalized("said \"One must first be able to read\"."),
        )
        assertEquals("[ x ] and { y }", normalized("[x] and {y}"))
        assertEquals("“ quoted ”", normalized("“quoted”"))
    }

    @Test
    fun `an inserted space maps to the punctuation it separates`() {
        val original = "read(or)"
        val speech = SpeechTextNormalizer.normalize(original)

        assertEquals("read ( or )", speech.text)
        // The spaces around "(" and ")" map to the mark that caused them, not to a neighbour.
        assertEquals(original.indexOf('('), speech.sourceIndexAt(4))
        assertEquals(original.indexOf('('), speech.sourceIndexAt(5))
        assertEquals(original.indexOf(')'), speech.sourceIndexAt(speech.text.lastIndex))
        assertEquals(4..4, speech.sourceRange(4, 6))
        assertEquals(5..6, speech.sourceRange(speech.text.indexOf("or"), speech.text.indexOf("or") + 2))
    }

    @Test
    fun `hash marks before numbers are dropped`() {
        // "#3" must read as the number, not as "number" plus a dropped token.
        assertEquals("three", normalized("#3"))
        assertEquals("issue three", normalized("issue #3"))
        assertEquals("C three", normalized("C#3"))
        assertEquals("# hashtag", normalized("#hashtag"))
    }

    @Test
    fun `operators and slashes do not glue words together`() {
        assertEquals("and / or", normalized("and/or"))
        assertEquals("C + +", normalized("C++"))
        assertEquals("a = b", normalized("a=b"))
        assertEquals("x | y ~ z", normalized("x|y~z"))
        assertEquals("AT and T", normalized("AT&T"))
        assertEquals("snake _ case", normalized("snake_case"))
    }

    @Test
    fun `urls speak their punctuation instead of dropping it`() {
        assertEquals(
            "h t t p s colon slash slash example dot com slash path",
            normalized("https://example.com/path"),
        )
        assertEquals(
            "h t t p colon slash slash w w w dot example dot com",
            normalized("http://www.example.com"),
        )
        assertEquals("w w w dot example dot com", normalized("www.example.com"))
        assertEquals("example dot com slash path", normalized("example.com/path"))
    }

    @Test
    fun `url queries and fragments keep their separators`() {
        assertEquals(
            "h t t p s colon slash slash example dot com slash search question mark q equals tts " +
                "and lang equals en",
            normalized("https://example.com/search?q=tts&lang=en"),
        )
        assertEquals(
            "example dot com slash docs hash install",
            normalized("example.com/docs#install"),
        )
        assertEquals(
            "example dot com question mark q equals one",
            normalized("example.com?q=1"),
        )
    }

    @Test
    fun `sentence punctuation is not swallowed by a url`() {
        assertEquals(
            "Visit h t t p s colon slash slash example dot com.",
            normalized("Visit https://example.com."),
        )
        assertEquals(
            "( see example dot com )",
            normalized("(see example.com)"),
        )
    }

    @Test
    fun `email addresses are read as words`() {
        assertEquals("admin at example dot com", normalized("admin@example.com"))
        assertEquals("first dot last at example dot co dot uk", normalized("first.last@example.co.uk"))
        assertEquals(
            "Write to admin at example dot com.",
            normalized("Write to admin@example.com."),
        )
        assertEquals(
            "admin at example dot com, then wait.",
            normalized("admin@example.com, then wait."),
        )
    }

    @Test
    fun `email source mapping stays inside the original text`() {
        val original = "Mail admin@example.com now."
        val speech = SpeechTextNormalizer.normalize(original)

        assertEquals("Mail admin at example dot com now.", speech.text)
        for (index in speech.text.indices) {
            assertTrue(speech.sourceIndexAt(index) in original.indices)
        }
    }

    @Test
    fun `url source mapping stays inside the original text`() {
        val original = "See https://example.com/path for details."
        val speech = SpeechTextNormalizer.normalize(original)

        assertTrue(speech.text.startsWith("See h t t p s colon slash slash"))
        for (index in speech.text.indices) {
            assertTrue(speech.sourceIndexAt(index) in 0 until original.length)
        }
    }

    @Test
    fun `four digit years read as years`() {
        assertEquals("nineteen sixty-eight", normalized("1968"))
        assertEquals("two thousand two", normalized("2002"))
        assertEquals("twenty seventeen", normalized("2017"))
        assertEquals("eighteen hundred", normalized("1800"))
        assertEquals("nineteen hundred", normalized("1900"))
        assertEquals("nineteen oh five", normalized("1905"))
        assertEquals("one thousand", normalized("1000"))
        assertEquals("two thousand", normalized("2000"))
        assertEquals("twenty twenty-six", normalized("2026"))
    }

    @Test
    fun `only plausible years get the year reading`() {
        assertEquals("April twenty-third, nineteen sixty-eight", normalized("April 23, 1968"))
        assertEquals("one thousand nine hundred sixty-eight percent", normalized("1968%"))
        assertEquals("one thousand nine hundred sixty-eight dollars", normalized("$1968"))
        assertEquals("one thousand nine hundred sixty-eight point five", normalized("1968.5"))
        // Glued to a unit suffix the token is a quantity, not a year.
        assertEquals("one thousand nine hundred sixty-eight px", normalized("1968px"))
        // Outside the year window the cardinal reading is kept.
        assertEquals("four thousand items", normalized("4000 items"))
    }

    @Test
    fun `decades pluralize naturally and other numeric plurals glue the s`() {
        assertEquals("the two thousands", normalized("the 2000s"))
        assertEquals("the twenty tens", normalized("the 2010s"))
        assertEquals("the nineteen nineties", normalized("the 1990s"))
        assertEquals("the nineteen eighties", normalized("the 1980s"))
        assertEquals("the nineteen hundreds", normalized("the 1900s"))
        assertEquals("the twenties", normalized("the 20s"))
        // Other numeric plurals glue the "s" to the number word so no lone "s" is spoken.
        assertEquals("fives", normalized("5s"))
        assertEquals("forties", normalized("40s"))
    }

    @Test
    fun `every output character maps inside the original text`() {
        val inputs = listOf(
            "by means of sight (or, in some cases, touch).",
            "The ability to read (and write) is called literacy.",
            "said \"One must first be able to read\".",
            "(NRP) and #3 and C++ and a/b",
            "April 23, 1968 and the 2010s and 1990s",
            "$1,968 and 1,968 and 1968% and 1968.5 and 1968px",
            "$500k and $2 million and $1.5 billion",
            "f(x) = [x] + {y} | z ~ w ^ v * u @ t",
            "orthography (spelling), punctuation",
            "Rock & Roll, AT&T, #hashtag, and/or",
        )

        for (original in inputs) {
            val speech = SpeechTextNormalizer.normalize(original)
            for (index in speech.text.indices) {
                val source = speech.sourceIndexAt(index)
                assertTrue(
                    "'${speech.text}' char $index maps outside the original '$original'",
                    source in 0 until original.length,
                )
            }
            for (start in speech.text.indices) {
                val range = speech.sourceRange(start, speech.text.length) ?: continue
                assertTrue(range.first >= 0)
                assertTrue(range.last < original.length)
            }
        }
    }

    @Test
    fun `mapped ranges never exceed the original length`() {
        val original = "$1,000,000 & 120382 • 21st — 2026-11-19"
        val speech = SpeechTextNormalizer.normalize(original)

        for (start in speech.text.indices) {
            for (length in 1..minOf(12, speech.text.length - start)) {
                val range = speech.sourceRange(start, start + length) ?: continue
                assertTrue("range starts before 0", range.first >= 0)
                assertTrue(
                    "range end ${range.last + 1} exceeds ${original.length}",
                    range.last + 1 <= original.length,
                )
            }
        }
    }

    @Test
    fun `empty and whitespace input`() {
        assertEquals("", normalized(""))
        assertEquals("   ", normalized("   "))
        val empty = SpeechTextNormalizer.normalize("")
        assertTrue(empty.text.isEmpty())
        assertEquals(null, empty.sourceRange(0, 1))
    }
}
