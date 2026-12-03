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
package com.mienaiknife.narra.data.models

import com.mienaiknife.narra.domain.models.Article

enum class SortOption {
    MANUAL,
    DATE_DESC,
    DATE_ASC,
    TITLE_ASC,
    TITLE_DESC,
    SOURCE_ASC,
    SOURCE_DESC,
    ;

    fun toggled(): SortOption = when (this) {
        MANUAL -> MANUAL
        DATE_DESC -> DATE_ASC
        DATE_ASC -> DATE_DESC
        TITLE_ASC -> TITLE_DESC
        TITLE_DESC -> TITLE_ASC
        SOURCE_ASC -> SOURCE_DESC
        SOURCE_DESC -> SOURCE_ASC
    }

    /**
     * Resolves the option to apply when this option is selected while [current] is active.
     * Selecting the active option again flips its direction; selecting any other option applies it.
     */
    fun selectedFrom(current: SortOption): SortOption = if (current == this) toggled() else this
}

/**
 * Applies [option] to [this] with the comparators the list screens expect. `MANUAL` keeps the
 * incoming order (the queue's manual order); the date comparators fall back to `0` when descending
 * and `Long.MAX_VALUE` when ascending so undated items sort last.
 */
fun List<Article>.sortedWithOption(option: SortOption): List<Article> = when (option) {
    SortOption.MANUAL -> this
    SortOption.DATE_DESC -> sortedByDescending { it.publishedTimestamp ?: 0L }
    SortOption.DATE_ASC -> sortedBy { it.publishedTimestamp ?: Long.MAX_VALUE }
    SortOption.TITLE_ASC -> sortedBy { it.title }
    SortOption.TITLE_DESC -> sortedByDescending { it.title }
    SortOption.SOURCE_ASC -> sortedBy { it.source }
    SortOption.SOURCE_DESC -> sortedByDescending { it.source }
}
