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
package com.mienaiknife.narra.ui.screens

import com.mienaiknife.narra.data.models.TtsModelCatalog
import com.mienaiknife.narra.domain.models.TtsModel
import com.mienaiknife.narra.domain.models.TtsModelType
import com.mienaiknife.narra.domain.models.VoiceGender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCatalogTest {
    private fun model(
        id: String,
        name: String,
        language: String,
        isDownloaded: Boolean = false,
    ) = TtsModel(
        id = id,
        name = name,
        language = language,
        type = TtsModelType.VITS,
        modelUrl = "",
        isDownloaded = isDownloaded,
    )

    @Test
    fun `voices are sorted alphabetically by name`() {
        val voices = sortModelsByName(
            listOf(
                model("es-2", "Zeta", "es"),
                model("en-2", "beta", "en"),
                model("en-1", "alpha", "en"),
                model("fr-1", "Gamma", "fr"),
            ),
        )

        assertEquals(
            listOf("alpha", "beta", "Gamma", "Zeta"),
            voices.map { it.name },
        )
    }

    @Test
    fun `filtering keeps only the requested language`() {
        val models = listOf(
            model("en-1", "Amy", "en"),
            model("es-1", "Dave", "es"),
            model("en-2", "Ryan", "en"),
        )

        assertEquals(listOf("en-1", "en-2"), filterModelsByLanguage(models, "en").map { it.id })
        assertEquals(models, filterModelsByLanguage(models, null))
        assertEquals(
            listOf("en-1", "en-2"),
            filterModels(models, VoiceFilter.Language("en")).map { it.id },
        )
    }

    @Test
    fun `all languages filter keeps the whole catalog`() {
        val models = listOf(
            model("en-1", "Amy", "en"),
            model("es-1", "Dave", "es", isDownloaded = true),
        )

        assertEquals(models, filterModels(models, VoiceFilter.AllLanguages))
    }

    @Test
    fun `downloaded filter keeps only voices on the device`() {
        val models = listOf(
            model("en-1", "Amy", "en"),
            model("es-1", "Dave", "es", isDownloaded = true),
        )

        assertEquals(
            listOf("es-1"),
            filterModels(models, VoiceFilter.Downloaded).map { it.id },
        )
    }

    @Test
    fun `filter keys survive process death`() {
        val filters = listOf(
            VoiceFilter.AllLanguages,
            VoiceFilter.Downloaded,
            VoiceFilter.Language("pt"),
        )

        filters.forEach { filter ->
            assertEquals(filter, voiceFilterFromKey(filter.toKey()))
        }
    }

    @Test
    fun `blank languages fall into the undetermined bucket`() {
        val models = listOf(model("x", "Voice", ""))

        assertEquals(listOf("x"), filterModelsByLanguage(models, "und").map { it.id })
        assertEquals(models, filterModels(models, VoiceFilter.Language("und")))
    }

    @Test
    fun `kokoro exposes curated voice names`() {
        val voices = curatedVoicesFor("kokoro-en-v0_19")

        assertEquals(11, voices.size)
        assertTrue(voices.any { it.id == 0 && it.name == "Julia" })
        assertTrue(voices.any { it.id == 5 && it.name == "Adam" })
    }

    @Test
    fun `kokoro speaker table matches the sherpa speaker names`() {
        val voices = curatedVoicesFor("kokoro-en-v0_19")

        // Ground truth from the model init log: speaker_names=af,af_bella,af_nicole,af_sarah,
        // af_sky,am_adam,am_michael,bf_emma,bf_isabella,bm_george,bm_lewis
        val expected = mapOf(
            0 to ("Julia" to VoiceGender.FEMALE),
            1 to ("Bella" to VoiceGender.FEMALE),
            2 to ("Nicole" to VoiceGender.FEMALE),
            3 to ("Sarah" to VoiceGender.FEMALE),
            4 to ("Sky" to VoiceGender.FEMALE),
            5 to ("Adam" to VoiceGender.MALE),
            6 to ("Michael" to VoiceGender.MALE),
            7 to ("Emma" to VoiceGender.FEMALE),
            8 to ("Isabella" to VoiceGender.FEMALE),
            9 to ("George" to VoiceGender.MALE),
            10 to ("Lewis" to VoiceGender.MALE),
        )

        assertEquals(expected, voices.associate { it.id to (it.name to it.gender) })
    }

    @Test
    fun `kokoro covers every speaker index exactly once`() {
        val ids = curatedVoicesFor("kokoro-en-v0_19").map { it.id }

        assertEquals((0..10).toList(), ids.sorted())
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `kokoro speaker names are unique`() {
        val names = curatedVoicesFor("kokoro-en-v0_19").map { it.name }

        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `kokoro british voices keep their genders`() {
        val voices = curatedVoicesFor("kokoro-en-v0_19").associateBy { it.id }

        // bf_emma, bf_isabella are British female; bm_george, bm_lewis are British male.
        assertEquals(VoiceGender.FEMALE, voices.getValue(7).gender)
        assertEquals(VoiceGender.FEMALE, voices.getValue(8).gender)
        assertEquals(VoiceGender.MALE, voices.getValue(9).gender)
        assertEquals(VoiceGender.MALE, voices.getValue(10).gender)
    }

    @Test
    fun `kokoro curated voices are sorted by name`() {
        val names = curatedVoicesFor("kokoro-en-v0_19").map { it.name }

        assertEquals(names.sorted(), names)
    }

    @Test
    fun `kokoro speaker count matches the curated voice list`() {
        val kokoro = TtsModelCatalog.defaultModels.single { it.id == "kokoro-en-v0_19" }

        assertEquals(kokoro.voice.speakerCount, curatedVoicesFor(kokoro.id).size)
    }

    @Test
    fun `other models have no curated voice list`() {
        assertTrue(curatedVoicesFor("vits-piper-en_US-amy-low").isEmpty())
        assertTrue(curatedVoicesFor(null).isEmpty())
    }
}
