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
package com.mienaiknife.narra.domain.models

import org.junit.Assert.assertEquals
import org.junit.Test

class ContentBlockTest {
    private fun cell(text: String) = ContentBlock.Table.Cell(RichText(text))

    @Test
    fun `table cell offsets match the flattened text`() {
        val table = ContentBlock.Table(
            listOf(
                listOf(cell("A"), cell("Bee")),
                listOf(cell("sea"), cell("dee")),
            ),
        )

        assertEquals("A Bee \nsea dee \n", table.text.text)
        assertEquals(listOf(listOf(0, 2), listOf(7, 11)), table.cellStartOffsets())
        table.rows.forEachIndexed { rowIndex, row ->
            row.forEachIndexed { columnIndex, cell ->
                val start = table.cellStartOffsets()[rowIndex][columnIndex]
                assertEquals(
                    cell.text.text,
                    table.text.text.substring(start, start + cell.text.length),
                )
            }
        }
    }

    @Test
    fun `table cell offsets skip missing cells`() {
        val table = ContentBlock.Table(
            listOf(
                listOf(cell("one"), cell("two")),
                listOf(cell("three")),
            ),
        )

        assertEquals("one two \nthree \n", table.text.text)
        assertEquals(listOf(listOf(0, 4), listOf(9)), table.cellStartOffsets())
    }
}
