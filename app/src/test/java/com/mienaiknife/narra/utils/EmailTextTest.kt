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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailTextTest {
    @Test
    fun `simple addresses are found`() {
        val matches = EmailText.findAll("Write to admin@example.com for help.")

        assertEquals(listOf("admin@example.com"), matches.map { it.text })
    }

    @Test
    fun `local part punctuation is part of the address`() {
        assertEquals(
            listOf("first.last+tag@example.co.uk"),
            EmailText.findAll("Contact first.last+tag@example.co.uk today.").map { it.text },
        )
    }

    @Test
    fun `trailing sentence punctuation is not part of the address`() {
        assertEquals(
            listOf("admin@example.com"),
            EmailText.findAll("Mail admin@example.com, then wait.").map { it.text },
        )
        assertEquals(
            listOf("admin@example.com"),
            EmailText.findAll("(see admin@example.com)").map { it.text },
        )
    }

    @Test
    fun `domains and mentions are not addresses`() {
        assertTrue(EmailText.findAll("See example.com and @mentions.").isEmpty())
        assertTrue(EmailText.findAll("Open README.md.").isEmpty())
    }

    @Test
    fun `is email accepts only a whole address`() {
        assertTrue(EmailText.isEmail("admin@example.com"))
        assertTrue(EmailText.isEmail("  first.last@example.co.uk  "))
        assertTrue(EmailText.isEmail("admin@example.com."))
        assertFalse(EmailText.isEmail("Write to admin@example.com"))
        assertFalse(EmailText.isEmail("admin@localhost"))
    }
}
