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
package com.mienaiknife.narra.data.repositories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForcedAlignerModelsTest {
    @Test
    fun `english resolves to the MFA alignment package`() {
        assertEquals("en", ForcedAlignerModels.directoryNameFor("en"))
        assertEquals("en", ForcedAlignerModels.directoryNameFor("en-US"))
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/fa-models/english-mfa-v3.1.0.tar.bz2",
            ForcedAlignerModels.urlFor("en-US"),
        )
    }

    @Test
    fun `languages without an aligner report no package`() {
        assertNull(ForcedAlignerModels.directoryNameFor("fr"))
        assertNull(ForcedAlignerModels.urlFor("fr"))
    }

    @Test
    fun `required files match what the native aligner opens`() {
        assertTrue(ForcedAlignerModels.requiredFiles.contains("final.alimdl"))
        assertTrue(ForcedAlignerModels.requiredFiles.contains("tree"))
        assertTrue(ForcedAlignerModels.requiredFiles.contains("lda.mat"))
        assertTrue(ForcedAlignerModels.requiredFiles.contains("meta.json"))
        assertTrue(ForcedAlignerModels.requiredFiles.contains(ForcedAlignerModels.LEXICON_FILE))
    }
}
