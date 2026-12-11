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
package com.mienaiknife.narra.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mienaiknife.narra.di.DatabaseModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    private val TEST_DB = "migration-test"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    @Throws(IOException::class)
    fun migrate16To17() {
        // Create earliest version of the database.
        helper.createDatabase(TEST_DB, 16).apply {
            // Insert some data that should be migrated
            execSQL(
                "INSERT INTO articles (id, title, source, progress, currentParagraphIndex, currentWordOffset, isFavorite, isFromFeed, isInQueue, queueOrder, createdAt, sortTimestamp) " +
                    "VALUES ('1', 'Test Article', 'Test Source', 0.5, 0, 0, 0, 1, 0, 0, 123456789, 123456789)",
            )
            close()
        }

        // Open latest version of the database. Room will validate the schema
        // once all migrations have been applied.
        val migration16to17 = DatabaseModule.migration16to17

        helper.runMigrationsAndValidate(TEST_DB, 17, true, migration16to17).apply {
            // Verify that the data was migrated correctly
            val cursor = query("SELECT isInInbox FROM articles WHERE id = '1'")
            cursor.moveToFirst()
            val isInInbox = cursor.getInt(0)
            assertEquals("Article should be marked as in Inbox by the migration", 1, isInInbox)
            cursor.close()

            // Verify index exists
            val indexCursor = query("PRAGMA index_list('articles')")
            var indexExists = false
            while (indexCursor.moveToNext()) {
                val name = indexCursor.getString(indexCursor.getColumnIndex("name"))
                if (name == "index_articles_isInInbox_sortTimestamp") {
                    indexExists = true
                    break
                }
            }
            indexCursor.close()
            assertTrue("Expected index_articles_isInInbox_sortTimestamp to exist", indexExists)
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate17To18() {
        helper.createDatabase(TEST_DB, 17).apply {
            execSQL(
                "INSERT INTO feeds (url, title, createdAt, notificationsEnabled) " +
                    "VALUES ('https://example.com/feed', 'Example Feed', 123456789, 0)",
            )
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 18, true, DatabaseModule.migration17to18).apply {
            val cursor = query("SELECT lastRefreshErrorAt FROM feeds WHERE url = 'https://example.com/feed'")
            assertTrue("Feed row should survive the migration", cursor.moveToFirst())
            assertTrue("New column should default to no error", cursor.isNull(0))
            cursor.close()
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate18To19() {
        helper.createDatabase(TEST_DB, 18).apply {
            execSQL(
                "INSERT INTO tts_models (id, name, language, description, type, modelUrl, tokensUrl, extraUrls, dataDir, sizeBytes, isDownloaded, progress, speakerId, lastError) " +
                    "VALUES ('kokoro-en-v0_19', 'Kokoro (English)', 'en', 'High quality multi-voice Kokoro TTS', 'KOKORO', " +
                    "'https://example.com/kokoro.tar.bz2', '', '', '/data/tts_models/kokoro', 80000000, 1, 0.5, 7, 'boom')",
            )
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 19, true, DatabaseModule.migration18to19).apply {
            val cursor = query(
                "SELECT isDownloaded, progress, dataDir, speakerId, lastError, " +
                    "voiceQuality, voiceGender, voiceLocale, voiceSpeakerCount " +
                    "FROM tts_models WHERE id = 'kokoro-en-v0_19'",
            )
            assertTrue("Model row should survive the migration", cursor.moveToFirst())
            assertEquals("Download state must survive", 1, cursor.getInt(0))
            assertEquals("Progress must survive", 0.5f, cursor.getFloat(1), 0.0001f)
            assertEquals("/data/tts_models/kokoro", cursor.getString(2))
            assertEquals("Selected speaker must survive", 7, cursor.getInt(3))
            assertEquals("Download error must survive", "boom", cursor.getString(4))
            assertEquals("Quality starts unknown until the catalog refresh", "UNKNOWN", cursor.getString(5))
            assertEquals("Gender starts unspecified until the catalog refresh", "UNSPECIFIED", cursor.getString(6))
            assertEquals("Locale falls back to the language code", "en", cursor.getString(7))
            assertEquals(1, cursor.getInt(8))
            cursor.close()

            val columns = query("PRAGMA table_info(tts_models)")
            var hasDescription = false
            while (columns.moveToNext()) {
                if (columns.getString(columns.getColumnIndex("name")) == "description") {
                    hasDescription = true
                    break
                }
            }
            columns.close()
            assertFalse("The free-text description column must be dropped", hasDescription)
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate19To20() {
        helper.createDatabase(TEST_DB, 19).apply {
            execSQL(
                "INSERT INTO articles (id, title, source, content, excerpt, imageUrl, localImageUrl, url, " +
                    "progress, currentParagraphIndex, currentWordOffset, isFavorite, isFromFeed, isInInbox, " +
                    "isInQueue, queueOrder, publishedAt, publishedTimestamp, feedUrl, duration, finishedAt, " +
                    "lastPlayedAt, createdAt, sortTimestamp) " +
                    "VALUES ('1', 'Survives', 'Example Feed', '<p>Hello</p>', 'ignored excerpt', " +
                    "'https://example.com/cover.png', '/images/cover.png', 'https://example.com/article', " +
                    "0.42, 3, 7, 1, 1, 1, 1, 4, '2025-01-02T03:04:05Z', 1735787045000, " +
                    "'https://example.com/feed', 60000, 111, 222, 100, 1735787045000)",
            )
            // Imported EPUB chapters used to keep their on-disk cover in `imageUrl`; the migration
            // has to move it to `localImageUrl` or the orphaned-image prune deletes the file.
            execSQL(
                "INSERT INTO articles (id, title, source, content, excerpt, imageUrl, localImageUrl, url, " +
                    "progress, currentParagraphIndex, currentWordOffset, isFavorite, isFromFeed, isInInbox, " +
                    "isInQueue, queueOrder, publishedAt, publishedTimestamp, feedUrl, duration, finishedAt, " +
                    "lastPlayedAt, createdAt, sortTimestamp) " +
                    "VALUES ('2', 'Chapter 1', 'A Book', '<p>Body</p>', NULL, " +
                    "'/images/epub_cover_1.jpg', NULL, 'epub://12345/0', " +
                    "0.0, 0, 0, 0, 0, 0, 1, 0, NULL, NULL, NULL, NULL, NULL, NULL, 100, 100)",
            )
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 20, true, DatabaseModule.migration19to20).apply {
            val cursor = query(
                "SELECT content, progress, currentParagraphIndex, currentWordOffset, isFavorite, isFromFeed, " +
                    "isInInbox, isInQueue, queueOrder, imageUrl, localImageUrl, url, publishedAt, " +
                    "publishedTimestamp, feedUrl, duration, finishedAt, lastPlayedAt, createdAt, sortTimestamp " +
                    "FROM articles WHERE id = '1'",
            )
            assertTrue("Article row should survive the migration", cursor.moveToFirst())
            assertEquals("HTML content must survive", "<p>Hello</p>", cursor.getString(0))
            assertEquals("Progress must survive", 0.42f, cursor.getFloat(1), 0.0001f)
            assertEquals("Paragraph index must survive", 3, cursor.getInt(2))
            assertEquals("Word offset must survive", 7, cursor.getInt(3))
            assertEquals("Favorite flag must survive", 1, cursor.getInt(4))
            assertEquals("Feed flag must survive", 1, cursor.getInt(5))
            assertEquals("Inbox flag must survive", 1, cursor.getInt(6))
            assertEquals("Queue flag must survive", 1, cursor.getInt(7))
            assertEquals("Queue order must survive", 4, cursor.getInt(8))
            assertEquals("https://example.com/cover.png", cursor.getString(9))
            assertEquals("/images/cover.png", cursor.getString(10))
            assertEquals("https://example.com/article", cursor.getString(11))
            assertEquals("2025-01-02T03:04:05Z", cursor.getString(12))
            assertEquals(1735787045000L, cursor.getLong(13))
            assertEquals("https://example.com/feed", cursor.getString(14))
            assertEquals(60000L, cursor.getLong(15))
            assertEquals("Finished timestamp must survive", 111L, cursor.getLong(16))
            assertEquals("Last played timestamp must survive", 222L, cursor.getLong(17))
            assertEquals(100L, cursor.getLong(18))
            assertEquals(1735787045000L, cursor.getLong(19))
            cursor.close()

            val columns = query("PRAGMA table_info(articles)")
            var hasExcerpt = false
            while (columns.moveToNext()) {
                if (columns.getString(columns.getColumnIndex("name")) == "excerpt") {
                    hasExcerpt = true
                    break
                }
            }
            columns.close()
            assertFalse("The unused excerpt column must be dropped", hasExcerpt)

            // The EPUB cover used to live in `imageUrl`; it must now be on `localImageUrl` with
            // `imageUrl` cleared, or pruning would delete the file from disk.
            val epubCursor = query("SELECT imageUrl, localImageUrl FROM articles WHERE id = '2'")
            assertTrue("EPUB row should survive the migration", epubCursor.moveToFirst())
            assertTrue("imageUrl must be cleared for imported books", epubCursor.isNull(0))
            assertEquals("/images/epub_cover_1.jpg", epubCursor.getString(1))
            epubCursor.close()
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate20To21() {
        helper.createDatabase(TEST_DB, 20).apply {
            execSQL(
                "INSERT INTO articles (id, title, source, progress, currentParagraphIndex, currentWordOffset, " +
                    "isFavorite, isFromFeed, isInInbox, isInQueue, queueOrder, createdAt, sortTimestamp) " +
                    "VALUES ('1', 'Test Article', 'Test Source', 0.0, 0, 0, 0, 1, 1, 0, 0, 100, 100)",
            )
            close()
        }

        helper.runMigrationsAndValidate(TEST_DB, 21, true, DatabaseModule.migration20to21).apply {
            val cursor = query("SELECT imageLookupAttempted FROM articles WHERE id = '1'")
            assertTrue("Article row should survive the migration", cursor.moveToFirst())
            assertEquals(
                "Existing articles must default to an unattempted image lookup",
                0,
                cursor.getInt(0),
            )
            cursor.close()
        }
    }

    @Test
    @Throws(IOException::class)
    fun migrate16To19() {
        helper.createDatabase(TEST_DB, 16).apply {
            execSQL(
                "INSERT INTO feeds (url, title, createdAt, notificationsEnabled) " +
                    "VALUES ('https://example.com/feed', 'Example Feed', 123456789, 0)",
            )
            execSQL(
                "INSERT INTO tts_models (id, name, language, description, type, modelUrl, tokensUrl, extraUrls, dataDir, sizeBytes, isDownloaded, progress, speakerId, lastError) " +
                    "VALUES ('legacy-model', 'Legacy', 'en', 'Legacy description', 'VITS', 'https://example.com/model.tar.bz2', '', '', NULL, 1000, 0, 0.0, 2, NULL)",
            )
            close()
        }

        helper.runMigrationsAndValidate(
            TEST_DB,
            19,
            true,
            DatabaseModule.migration16to17,
            DatabaseModule.migration17to18,
            DatabaseModule.migration18to19,
        ).apply {
            val feedCursor = query("SELECT lastRefreshErrorAt FROM feeds WHERE url = 'https://example.com/feed'")
            assertTrue("Feed row should survive the migration", feedCursor.moveToFirst())
            assertTrue("New feed column should default to no error", feedCursor.isNull(0))
            feedCursor.close()

            val modelCursor = query("SELECT speakerId, voiceLocale FROM tts_models WHERE id = 'legacy-model'")
            assertTrue("Model row should survive the migration", modelCursor.moveToFirst())
            assertEquals(2, modelCursor.getInt(0))
            assertEquals("en", modelCursor.getString(1))
            modelCursor.close()
        }
    }

    @Test
    fun testMigrationIdempotency() {
        helper.createDatabase(TEST_DB, 16).apply {
            close()
        }

        val migration16to17 = DatabaseModule.migration16to17

        // Run migration first time
        helper.runMigrationsAndValidate(TEST_DB, 17, true, migration16to17).close()

        // Re-open the already-migrated database. Room sees version 17 and skips the
        // migration, so this only re-runs schema validation.
        helper.runMigrationsAndValidate(TEST_DB, 17, true, migration16to17).apply {
            // If it wasn't idempotent, it would crash or fail validation
            val cursor = query("SELECT isInInbox FROM articles")
            cursor.close()
        }
    }
}
