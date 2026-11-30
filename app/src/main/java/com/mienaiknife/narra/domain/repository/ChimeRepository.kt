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

import java.io.File
import java.io.InputStream

/** Outcome of importing a user-supplied chime. */
sealed interface ChimeImportResult {
    data class Success(val durationMs: Long) : ChimeImportResult

    data class Rejected(val reason: ChimeRejection) : ChimeImportResult
}

/** Why a user-supplied chime was refused. Each maps to a user-facing message. */
enum class ChimeRejection {
    /** The file extension is not one of the supported audio containers. */
    UNSUPPORTED_FORMAT,

    /** The file exceeds [ChimeRepository.MAX_SIZE_BYTES]. */
    TOO_LARGE,

    /** The audio is longer than [ChimeRepository.MAX_DURATION_MS]. */
    TOO_LONG,

    /** The file could not be decoded as audio. */
    UNREADABLE,
}

/**
 * Stores the optional user-supplied chime that plays before a queued article's title.
 *
 * At most one custom chime is kept; importing a new one replaces it. The built-in chime is a raw
 * resource rather than part of this repository, so [customChimeFile] returning `null` always means
 * "use the default". Files are copied into app-private storage instead of holding a document URI
 * open: playback happens later from a service and must not depend on a provider grant surviving.
 */
interface ChimeRepository {
    /** The active custom chime, or `null` when the built-in chime should be used. */
    suspend fun customChimeFile(): File?

    /** Copies [input] into private storage when it is a supported, short enough audio file. */
    suspend fun importChime(displayName: String, input: InputStream): ChimeImportResult

    /** Deletes the custom chime so the built-in chime is used again. */
    suspend fun clearCustomChime()

    companion object {
        /** Longest accepted custom chime, in milliseconds. */
        const val MAX_DURATION_MS = 10_000L

        /** Largest accepted custom chime, in bytes. */
        const val MAX_SIZE_BYTES = 5L * 1024L * 1024L
    }
}
