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

/**
 * A user-supplied pronunciation for a word or phrase.
 *
 * [input] is the text exactly as the user typed it in [notation] (American English ARPAbet or
 * English X-SAMPA), kept so the editor can reopen the entry without converting backwards. [ipa] is
 * the canonical phone string produced by the converter at save time and appended to the merged
 * lexicon. Both notations map onto the phone inventory of the English lexicon.
 *
 * [language] scopes the entry; only English lexicons are supported today. Entries apply to every
 * English voice (American and British alike) because per-accent pronunciations are deferred.
 */
data class CustomPronunciation(
    val word: String,
    val input: String,
    val notation: PronunciationNotation,
    val ipa: String,
    val language: String = DEFAULT_LANGUAGE,
) {
    companion object {
        const val DEFAULT_LANGUAGE: String = "en"
    }
}
