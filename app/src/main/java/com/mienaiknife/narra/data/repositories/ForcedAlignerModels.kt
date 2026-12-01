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

import com.mienaiknife.narra.data.NetworkConstants

/**
 * Language-scoped forced-alignment models used to derive exact per-word timings for highlighting.
 *
 * Sherpa-ONNX 2.x's `ForcedAligner` is a classic Kaldi HMM/GMM aligner: it aligns the synthesized
 * audio against the transcript it was generated from and returns phone and word intervals. Like the
 * pronunciation lexicons in [ModelLexicons], the packages are large and downloaded at runtime; they
 * are never bundled in the APK.
 *
 * The English package is `english-mfa-v3.1.0` from the `fa-models` release. It is a re-packaging of
 * the Montreal Forced Aligner `english_mfa` acoustic model (CC BY 4.0), so the attribution shown in
 * the licenses screen must list it.
 */
internal object ForcedAlignerModels {
    /** Kaldi alignment package: acoustic model, tree, LDA matrix, metadata, phones and lexicon. */
    private const val ENGLISH_ARCHIVE = "english-mfa-v3.1.0.tar.bz2"

    /**
     * Files the native aligner opens. Sherpa-ONNX logs a warning and calls `abort()` when one is
     * absent, so the engine checks this list *before* constructing a `ForcedAligner` and the
     * repository only treats a directory as installed when every file is there.
     */
    val requiredFiles = listOf(
        "final.alimdl",
        "tree",
        "lda.mat",
        "meta.json",
        "phones.txt",
        LEXICON_FILE,
    )

    /** Pronunciation dictionary inside the package, passed separately to `ForcedAlignerConfig`. */
    const val LEXICON_FILE = "lexicon.txt"

    private val archives = mapOf("en" to ENGLISH_ARCHIVE)

    /** Directory name a language's aligner is installed under, or `null` when unsupported. */
    fun directoryNameFor(language: String): String? = ModelLexicons.primarySubtag(language).takeIf { archives.containsKey(it) }

    fun urlFor(language: String): String? {
        val archive = archives[ModelLexicons.primarySubtag(language)] ?: return null
        return "${NetworkConstants.SHERPA_ALIGNER_MODELS_BASE_URL}/$archive"
    }
}
