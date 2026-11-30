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
package com.mienaiknife.narra.data.settings

import java.io.File

/**
 * Reads the duration of a candidate chime file and proves it can be decoded.
 *
 * Split out of [ChimeRepositoryImpl] so the import rules are testable without the framework media
 * stack; the Android implementation is [AndroidChimeProbe].
 */
interface ChimeProbe {
    /** Returns the duration in milliseconds, or `null` when the file is not decodable audio. */
    suspend fun durationMs(file: File): Long?
}
