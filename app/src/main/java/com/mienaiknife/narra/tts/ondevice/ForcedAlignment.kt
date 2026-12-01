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

import com.k2fsa.sherpa.onnx.ForcedAligner
import com.k2fsa.sherpa.onnx.ForcedAlignerConfig
import com.mienaiknife.narra.data.repositories.ForcedAlignerModels
import com.mienaiknife.narra.utils.Log
import java.io.File

/**
 * One word the aligner matched, timed against the sentence audio handed to [SherpaForcedAligner.align].
 *
 * @property text the word the aligner resolved the transcript token to (punctuation is dropped).
 */
internal data class AlignedWord(
    val text: String,
    val startSeconds: Float,
    val endSeconds: Float,
)

/**
 * Thin wrapper around Sherpa-ONNX's `ForcedAligner`, which turns synthesized audio plus the
 * transcript that produced it into word intervals.
 *
 * The aligner is not thread-safe and its native calls block for a few milliseconds per sentence, so
 * [SherpaTtsEngine] serializes access with its own lock. Native failures are caught and reported as
 * `null`; the caller then keeps the character-weight estimate, so highlighting degrades instead of
 * stalling playback. A missing model file is checked before construction because the native
 * library calls `abort()` (SIGABRT) instead of returning an error for one.
 */
internal class SherpaForcedAligner private constructor(
    private val aligner: ForcedAligner,
    val language: String,
) {
    /**
     * Returns the aligned words, or `null` when this utterance cannot be aligned (an empty stream,
     * a transcript the model cannot match, or a native error).
     */
    fun align(samples: FloatArray, sampleRate: Int, text: String): List<AlignedWord>? {
        if (samples.isEmpty() || sampleRate <= 0 || text.isBlank()) return null

        val stream = try {
            aligner.createStream()
        } catch (e: Exception) {
            Log.w(TAG, "Could not create an alignment stream: ${e.message}")
            return null
        }

        return try {
            stream.acceptWaveform(samples, sampleRate)
            aligner.compute(stream, text)
                .tiers
                .firstOrNull { it.name.equals(WORDS_TIER, ignoreCase = true) }
                ?.intervals
                ?.asSequence()
                ?.filter { it.text.isNotBlank() }
                ?.map { AlignedWord(it.text, it.start, it.end) }
                ?.toList()
                ?.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            // Native alignment failures are expected for odd utterances (very short sentences,
            // transcripts the acoustic model cannot reach); the estimate covers them.
            Log.w(TAG, "Forced alignment failed: ${e.message}")
            null
        } finally {
            try {
                stream.release()
            } catch (_: Exception) {
                // The stream may already be released by a failed native call.
            }
        }
    }

    fun release() {
        try {
            aligner.release()
        } catch (e: Exception) {
            Log.w(TAG, "Could not release the forced aligner: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "SherpaForcedAligner"

        /** Tier that carries word intervals; the `phones` tier is not used. */
        private const val WORDS_TIER = "words"

        /**
         * Opens the aligner in [directory], or returns `null` when the package is incomplete or the
         * native library rejects it.
         */
        fun open(directory: File, language: String): SherpaForcedAligner? {
            val missing = ForcedAlignerModels.requiredFiles.filterNot { File(directory, it).isFile }
            if (missing.isNotEmpty()) {
                Log.w(TAG, "Forced aligner is missing ${missing.joinToString()} in ${directory.absolutePath}")
                return null
            }

            val config = ForcedAlignerConfig(
                modelDir = directory.absolutePath,
                lexicon = File(directory, ForcedAlignerModels.LEXICON_FILE).absolutePath,
            )
            return try {
                SherpaForcedAligner(ForcedAligner(config = config), language)
            } catch (e: Exception) {
                Log.e(TAG, "Could not open the forced aligner in ${directory.absolutePath}", e)
                null
            }
        }
    }
}
