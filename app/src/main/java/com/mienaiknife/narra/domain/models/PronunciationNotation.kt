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

import java.util.Locale

/**
 * Input notation accepted in the pronunciation editor.
 *
 * Both notations convert to the canonical IPA phone string stored on [CustomPronunciation].
 * [ARPABET] uses American English symbols; [XSAMPA] covers the English phone set shared by the
 * American and British lexicons.
 */
enum class PronunciationNotation(val storageName: String) {
    ARPABET("arpabet"),
    XSAMPA("xsampa"),
    ;

    companion object {
        /** Parses a stored name, returning `null` when [value] is not a known notation. */
        fun fromStorageName(value: String?): PronunciationNotation? {
            val normalized = value?.trim()?.lowercase(Locale.ROOT) ?: return null
            return entries.firstOrNull { it.storageName == normalized }
        }
    }
}
