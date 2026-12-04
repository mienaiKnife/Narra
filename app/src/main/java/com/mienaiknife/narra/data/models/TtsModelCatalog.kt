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

import com.mienaiknife.narra.data.NetworkConstants
import com.mienaiknife.narra.domain.models.TtsModel
import com.mienaiknife.narra.domain.models.TtsModelType
import com.mienaiknife.narra.domain.models.VoiceGender
import com.mienaiknife.narra.domain.models.VoiceProfile
import com.mienaiknife.narra.domain.models.VoiceQuality

/**
 * The voices Narra ships with. Metadata lives here instead of in free-text descriptions so every
 * entry has the same shape, the list can be tested, and translations never drift from the catalog.
 *
 * `sizeBytes` is the exact byte count of the primary download (`modelUrl`), measured with a `HEAD`
 * request against the release asset. Re-measure it when pointing an entry at a different asset.
 */
internal object TtsModelCatalog {
    val defaultModels: List<TtsModel> =
        listOf(
            TtsModel(
                id = "vits-piper-en_US-amy-low",
                name = "Piper Amy",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.LOW,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-amy-low.tar.bz2",
                sizeBytes = 67_095_344,
            ),
            TtsModel(
                id = "vits-piper-en_US-ryan-medium",
                name = "Piper Ryan",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.MALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-ryan-medium.tar.bz2",
                sizeBytes = 67_213_100,
            ),
            TtsModel(
                id = "vits-piper-en_US-danny-low",
                name = "Piper Danny",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.LOW,
                    gender = VoiceGender.MALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-danny-low.tar.bz2",
                sizeBytes = 67_107_780,
            ),
            TtsModel(
                id = "vits-piper-en_US-joe-medium",
                name = "Piper Joe",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.MALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-joe-medium.tar.bz2",
                sizeBytes = 67_169_394,
            ),
            TtsModel(
                id = "vits-piper-en_US-john-medium",
                name = "Piper John",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.MALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-john-medium.tar.bz2",
                sizeBytes = 67_249_181,
            ),
            TtsModel(
                id = "vits-piper-en_US-kathleen-low",
                name = "Piper Kathleen",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.LOW,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-kathleen-low.tar.bz2",
                sizeBytes = 67_118_360,
            ),
            TtsModel(
                id = "vits-piper-en_US-kristin-medium",
                name = "Piper Kristin",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-kristin-medium.tar.bz2",
                sizeBytes = 67_259_230,
            ),
            TtsModel(
                id = "vits-piper-en_US-lessac-medium",
                name = "Piper Lessac",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-lessac-medium.tar.bz2",
                sizeBytes = 67_230_653,
            ),
            TtsModel(
                id = "vits-piper-en_US-lessac-high",
                name = "Piper Lessac High",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.HIGH,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-lessac-high.tar.bz2",
                sizeBytes = 115_545_841,
            ),
            TtsModel(
                id = "vits-piper-en_US-norman-medium",
                name = "Piper Norman",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.MEDIUM,
                    gender = VoiceGender.MALE,
                    locale = "en-US",
                ),
                type = TtsModelType.VITS,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/vits-piper-en_US-norman-medium.tar.bz2",
                sizeBytes = 67_203_672,
            ),
            TtsModel(
                id = "kokoro-en-v0_19",
                name = "Kokoro v0.19",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.HIGH,
                    gender = VoiceGender.MIXED,
                    // 7 American and 4 British speakers: a language-only tag is honest for the
                    // whole model, where `en-US` would mislabel the British voices.
                    locale = "en",
                    speakerCount = 11,
                ),
                type = TtsModelType.KOKORO,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/kokoro-en-v0_19.tar.bz2",
                sizeBytes = 319_625_534,
            ),
            TtsModel(
                id = "matcha-icefall-en_US-ljspeech",
                name = "Matcha Icefall",
                language = "en",
                voice = VoiceProfile(
                    quality = VoiceQuality.HIGH,
                    gender = VoiceGender.FEMALE,
                    locale = "en-US",
                ),
                type = TtsModelType.MATCHA,
                modelUrl = "${NetworkConstants.SHERPA_MODELS_BASE_URL}/matcha-icefall-en_US-ljspeech.tar.bz2",
                // The archive ships only the acoustic model and tokens; Matcha needs a separate
                // vocoder, which `SherpaTtsEngine` opens as `vocoder.onnx`.
                extraUrls = mapOf(
                    "vocoder.onnx" to
                        "${NetworkConstants.SHERPA_VOCODERS_BASE_URL}/vocos-22khz-univ.onnx",
                ),
                sizeBytes = 76_764_067,
            ),
        )
}
