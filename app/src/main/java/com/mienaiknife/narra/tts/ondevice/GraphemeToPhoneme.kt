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

/**
 * Source of pronunciations for words that no downloaded dictionary contains.
 *
 * Implementations return phones in the shared lexicon inventory as a space-separated IPA string.
 * `PhonemePlanner` concatenates them into the model's `GenerationConfig.phonemeCodepoints` layout.
 * Returning `null` means the word could not be phonemized; callers keep the existing spelling
 * fallback.
 *
 * Keeping this an interface leaves room for a different source (for example a small neural G2P)
 * without changing the synthesis path.
 */
internal interface GraphemeToPhoneme {
    /**
     * IPA phones for [word], or `null` when the word cannot be phonemized.
     *
     * The word is expected to contain ASCII letters only. Callers resolve possessives, hyphens and
     * acronyms before asking for a pronunciation.
     */
    fun phonemize(word: String): String?
}
