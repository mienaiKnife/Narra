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

import com.mienaiknife.narra.domain.models.CustomPronunciation
import com.mienaiknife.narra.domain.models.PronunciationNotation
import com.mienaiknife.narra.domain.pronunciation.ArpabetToIpa
import com.mienaiknife.narra.utils.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * Serialized shape of a user pronunciation. Kept separate from the domain model so the stored JSON
 * can evolve without changing [CustomPronunciation].
 *
 * Version 2 stores the canonical [ipa] alongside the original [input] and [notation] used to
 * produce it. Version 1 entries stored only `arpabet`; [CustomPronunciationDocument.decode]
 * converts them to canonical IPA on read.
 */
@Serializable
data class CustomPronunciationEntry(
    val word: String,
    val ipa: String,
    val input: String,
    val notation: String,
    val language: String = CustomPronunciation.DEFAULT_LANGUAGE,
) {
    fun toDomain(): CustomPronunciation = CustomPronunciation(
        word = word,
        input = input,
        notation = PronunciationNotation.fromStorageName(notation) ?: PronunciationNotation.ARPABET,
        ipa = ipa,
        language = language,
    )

    companion object {
        fun fromDomain(entry: CustomPronunciation): CustomPronunciationEntry = CustomPronunciationEntry(
            word = entry.word,
            ipa = entry.ipa,
            input = entry.input,
            notation = entry.notation.storageName,
            language = entry.language,
        )
    }
}

/**
 * Contents of the `custom_pronunciations` settings entry.
 *
 * Decoding is deliberately forgiving: a corrupt or partially written value must not break the
 * settings flow, so [decode] logs and falls back to an empty document. Version 1 documents keep
 * working: their ARPAbet entries are migrated to canonical IPA and the document is upgraded to
 * [CURRENT_VERSION] the next time it is written.
 */
@Serializable
data class CustomPronunciationDocument(
    val version: Int = CURRENT_VERSION,
    val entries: List<CustomPronunciationEntry> = emptyList(),
) {
    fun encode(): String = json.encodeToString(this)

    fun toDomain(): List<CustomPronunciation> = entries.map { it.toDomain() }

    companion object {
        const val CURRENT_VERSION: Int = 2

        private const val TAG = "CustomPronunciationDocument"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun decode(text: String?): CustomPronunciationDocument {
            if (text.isNullOrBlank()) return CustomPronunciationDocument()
            return try {
                val root = json.parseToJsonElement(text).jsonObject
                val entriesElement = root["entries"] ?: return CustomPronunciationDocument()
                val entries = entriesElement.jsonArray.mapNotNull { element ->
                    decodeEntry(element.jsonObject)
                }
                CustomPronunciationDocument(entries = entries)
            } catch (e: Exception) {
                Log.e(TAG, "Could not read stored custom pronunciations; starting empty", e)
                CustomPronunciationDocument()
            }
        }

        private fun decodeEntry(obj: JsonObject): CustomPronunciationEntry? {
            val word = obj.string("word") ?: throw IllegalArgumentException("Entry is missing a word")
            val language = obj.string("language") ?: CustomPronunciation.DEFAULT_LANGUAGE
            val ipa = obj.string("ipa")
            if (ipa != null) {
                val input = obj.string("input")
                    ?: throw IllegalArgumentException("Entry '$word' is missing its input")
                val notation = PronunciationNotation.fromStorageName(obj.string("notation"))
                    ?: throw IllegalArgumentException("Entry '$word' has an unknown notation")
                return CustomPronunciationEntry(
                    word = word,
                    ipa = ipa,
                    input = input,
                    notation = notation.storageName,
                    language = language,
                )
            }

            val legacyArpabet = obj.string("arpabet")
                ?: throw IllegalArgumentException("Entry '$word' is missing a pronunciation")
            return when (val converted = ArpabetToIpa.convert(legacyArpabet)) {
                is ArpabetToIpa.Result.Success -> CustomPronunciationEntry(
                    word = word,
                    ipa = converted.ipa,
                    input = legacyArpabet,
                    notation = PronunciationNotation.ARPABET.storageName,
                    language = language,
                )

                is ArpabetToIpa.Result.Failure -> {
                    Log.w(TAG, "Skipping legacy pronunciation for '$word': ${converted.reason}")
                    null
                }
            }
        }

        private fun JsonObject.string(name: String): String? {
            val element = this[name] ?: return null
            if (element is JsonNull) return null
            return (element as? JsonPrimitive)?.contentOrNull
        }

        fun fromDomain(entries: List<CustomPronunciation>): CustomPronunciationDocument = CustomPronunciationDocument(
            entries = entries.map { CustomPronunciationEntry.fromDomain(it) },
        )
    }
}
