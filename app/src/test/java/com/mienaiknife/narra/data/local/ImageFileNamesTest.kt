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
package com.mienaiknife.narra.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageFileNamesTest {
    @Test
    fun `the same URL always maps to the same file name`() {
        val url = "https://example.com/banner.jpg"

        assertEquals(ImageFileNames.forUrl(url), ImageFileNames.forUrl(url))
    }

    @Test
    fun `different URLs map to different file names`() {
        assertNotEquals(
            ImageFileNames.forUrl("https://example.com/a.jpg"),
            ImageFileNames.forUrl("https://example.com/b.jpg"),
        )
    }

    @Test
    fun `the name is a bounded hex digest with the image prefix`() {
        val name = ImageFileNames.forUrl("https://example.com/banner.jpg")

        assertTrue("unexpected name: $name", name.startsWith("img_"))
        val hash = name.removePrefix("img_")
        assertEquals(32, hash.length)
        assertTrue("unexpected hash: $hash", hash.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `identical content maps to the same name`() {
        val bytes = byteArrayOf(1, 2, 3)

        assertEquals(ImageFileNames.forContent(bytes), ImageFileNames.forContent(bytes.copyOf()))
    }
}
