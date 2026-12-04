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

import com.mienaiknife.narra.domain.pronunciation.ArpabetToIpa
import java.util.Locale

/**
 * English grapheme-to-phoneme conversion backed by the CMU6 letter-to-sound rules.
 *
 * The rules output ARPAbet; [ArpabetToIpa] turns that into the IPA phone inventory the shared
 * Sherpa-ONNX lexicon and the on-device models use. The only symbol the rules emit that ARPAbet
 * lacks is `ax`, the schwa; it maps to `AH0`.
 *
 * This is a fallback for words no dictionary contains, not a replacement for lexicon lookup.
 * Regular inflections and compounds are preferably resolved by `SpeechTextPreparer` first, because
 * a dictionary pronunciation is more reliable than a rule-generated one.
 */
internal class EnglishLtsGraphemeToPhoneme(
    private val rules: LtsRules = LtsRules.default(),
) : GraphemeToPhoneme {
    override fun phonemize(word: String): String? {
        if (word.isEmpty()) return null
        val normalized = word.lowercase(Locale.ROOT)
        if (normalized.any { it !in 'a'..'z' }) return null

        val phones = rules.phonemize(normalized)
        if (phones.isEmpty()) return null

        val arpabet = phones.joinToString(" ") { phone ->
            if (phone == "ax") "AH0" else phone.uppercase(Locale.ROOT)
        }
        return when (val result = ArpabetToIpa.convert(arpabet)) {
            is ArpabetToIpa.Result.Success -> result.ipa
            is ArpabetToIpa.Result.Failure -> null
        }
    }
}
