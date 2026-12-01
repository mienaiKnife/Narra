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

import com.mienaiknife.narra.domain.models.TtsModelType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SherpaModelFilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a matcha install without its vocoder is reported missing`() {
        val modelDir = tempFolder.newFolder("matcha")
        File(modelDir, "model.onnx").createNewFile()
        File(modelDir, "tokens.txt").createNewFile()

        assertEquals(
            listOf("vocoder.onnx"),
            SherpaTtsEngine.missingModelFiles(modelDir, TtsModelType.MATCHA),
        )
    }

    @Test
    fun `a complete matcha install has no missing files`() {
        val modelDir = tempFolder.newFolder("matcha")
        SherpaTtsEngine.requiredModelFiles(TtsModelType.MATCHA).forEach {
            File(modelDir, it).createNewFile()
        }

        assertEquals(
            emptyList<String>(),
            SherpaTtsEngine.missingModelFiles(modelDir, TtsModelType.MATCHA),
        )
    }

    @Test
    fun `every model type requires the acoustic model file`() {
        TtsModelType.entries.forEach { type ->
            assertTrue(
                "$type must require its primary model file",
                SherpaTtsEngine.requiredModelFiles(type).any { it.endsWith(".onnx") },
            )
        }
    }
}
