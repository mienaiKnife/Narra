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
package com.mienaiknife.narra.domain.repository

import com.mienaiknife.narra.domain.models.TtsModel
import kotlinx.coroutines.flow.Flow

interface ModelRepository {
    /**
     * Returns a list of all available TTS models.
     */
    fun getAvailableModels(): Flow<List<TtsModel>>

    /**
     * Enqueues a model download task using WorkManager.
     * @param modelId The ID of the model to download.
     */
    fun enqueueDownload(modelId: String)

    /**
     * Cancels an ongoing model download and resets its progress, so the UI offers the download
     * action again even when no worker is left to observe the cancellation.
     * @param modelId The ID of the model to cancel.
     */
    suspend fun cancelDownload(modelId: String)

    /**
     * Triggers the download of a model.
     * @param modelId The ID of the model to download.
     */
    suspend fun downloadModel(modelId: String): Result<Unit>

    /**
     * Deletes a downloaded model from local storage.
     * @param modelId The ID of the model to delete.
     */
    suspend fun deleteModel(modelId: String): Result<Unit>

    /**
     * Returns the local directory path where the model is stored, if downloaded.
     * @param modelId The ID of the model.
     */
    suspend fun getModelPath(modelId: String): String?

    /**
     * Ensures the shared, language-scoped pronunciation lexicon required by Sherpa-ONNX 2.x is
     * stored locally, downloading it on first use, and returns its absolute path.
     *
     * The file is shared by every model of the same language. Returns `null` when Narra has no
     * lexicon for [language]; callers must refuse to synthesize rather than fall back to silence.
     */
    suspend fun ensureLexiconAvailable(language: String): String?

    /**
     * Ensures the language-scoped forced-alignment model is stored locally, downloading it on
     * first use, and returns its directory. The engine aligns each synthesized sentence against
     * its transcript to time word highlighting exactly instead of estimating it from the text.
     *
     * Like [ensureLexiconAvailable], the package is shared by every model of the same language.
     * Returns `null` when Narra has no aligner for [language]; callers keep the estimated timings.
     */
    suspend fun ensureForcedAlignerAvailable(language: String): String?

    /**
     * Seeds the default models on first run, and on later runs refreshes their catalog metadata
     * (names, structured voice profiles, URLs) while preserving download state and the selected
     * speaker. Rows that are no longer present are not re-inserted.
     */
    suspend fun ensureDefaultModelsInitialized()
}
