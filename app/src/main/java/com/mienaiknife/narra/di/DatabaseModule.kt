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
package com.mienaiknife.narra.di

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.mienaiknife.narra.data.local.AppDatabase
import com.mienaiknife.narra.data.local.dao.ArticleDao
import com.mienaiknife.narra.data.local.dao.FeedDao
import com.mienaiknife.narra.data.local.dao.TtsModelDao
import com.mienaiknife.narra.utils.SecurityManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.IOException
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    val migration16to17 =
        object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Check if column exists before adding it (idempotency fix)
                val cursor = db.query("PRAGMA table_info(articles)")
                var columnExists = false
                while (cursor.moveToNext()) {
                    val nameIndex = cursor.getColumnIndex("name")
                    if (nameIndex != -1) {
                        val name = cursor.getString(nameIndex)
                        if (name == "isInInbox") {
                            columnExists = true
                            break
                        }
                    }
                }
                cursor.close()

                if (!columnExists) {
                    db.execSQL("ALTER TABLE articles ADD COLUMN isInInbox INTEGER NOT NULL DEFAULT 0")
                }

                db.execSQL("CREATE INDEX IF NOT EXISTS index_articles_isInInbox_sortTimestamp ON articles(isInInbox, sortTimestamp)")

                // For existing feed articles, mark them as in Inbox if they are not in queue and not played
                db.execSQL(
                    "UPDATE articles SET isInInbox = 1 WHERE isFromFeed = 1 AND isInQueue = 0 AND progress < 1.0 AND finishedAt IS NULL",
                )
            }
        }

    val migration17to18 =
        object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE feeds ADD COLUMN lastRefreshErrorAt INTEGER")
            }
        }

    /**
     * Replaces the free-text `description` with the structured [VoiceProfile][com.mienaiknife.narra.domain.models.VoiceProfile]
     * columns. SQLite below 3.35 cannot drop a column, so the table is rebuilt and every row copied.
     * `voiceLocale` is seeded from `language` as a fallback; the next startup refresh replaces it
     * with the catalog's BCP-47 tag.
     */
    val migration18to19 =
        object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tts_models_new` (" +
                        "`id` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`language` TEXT NOT NULL, " +
                        "`type` TEXT NOT NULL, " +
                        "`modelUrl` TEXT NOT NULL, " +
                        "`tokensUrl` TEXT NOT NULL, " +
                        "`extraUrls` TEXT NOT NULL, " +
                        "`dataDir` TEXT, " +
                        "`sizeBytes` INTEGER NOT NULL, " +
                        "`isDownloaded` INTEGER NOT NULL, " +
                        "`progress` REAL NOT NULL, " +
                        "`speakerId` INTEGER, " +
                        "`lastError` TEXT, " +
                        "`voiceQuality` TEXT NOT NULL, " +
                        "`voiceGender` TEXT NOT NULL, " +
                        "`voiceLocale` TEXT NOT NULL, " +
                        "`voiceSpeakerCount` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "INSERT INTO `tts_models_new` (" +
                        "`id`, `name`, `language`, `type`, `modelUrl`, `tokensUrl`, `extraUrls`, " +
                        "`dataDir`, `sizeBytes`, `isDownloaded`, `progress`, `speakerId`, `lastError`, " +
                        "`voiceQuality`, `voiceGender`, `voiceLocale`, `voiceSpeakerCount`) " +
                        "SELECT `id`, `name`, `language`, `type`, `modelUrl`, `tokensUrl`, `extraUrls`, " +
                        "`dataDir`, `sizeBytes`, `isDownloaded`, `progress`, `speakerId`, `lastError`, " +
                        "'UNKNOWN', 'UNSPECIFIED', `language`, 1 FROM `tts_models`",
                )
                db.execSQL("DROP TABLE `tts_models`")
                db.execSQL("ALTER TABLE `tts_models_new` RENAME TO `tts_models`")
            }
        }

    /**
     * Drops the never-read and never-rendered `excerpt` column and realigns the indices with the
     * read paths (favorites are ordered by `createdAt`, feed lists by `sortTimestamp`; `title` has
     * no usable index because search filters with a leading-wildcard `LIKE`). SQLite below 3.35
     * cannot drop a column, so the table is rebuilt and every surviving row copied explicitly.
     */
    val migration19to20 =
        object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `articles_new` (" +
                        "`id` TEXT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`source` TEXT NOT NULL, " +
                        "`content` TEXT, " +
                        "`imageUrl` TEXT, " +
                        "`localImageUrl` TEXT, " +
                        "`url` TEXT, " +
                        "`progress` REAL NOT NULL, " +
                        "`currentParagraphIndex` INTEGER NOT NULL, " +
                        "`currentWordOffset` INTEGER NOT NULL, " +
                        "`isFavorite` INTEGER NOT NULL, " +
                        "`isFromFeed` INTEGER NOT NULL, " +
                        "`isInInbox` INTEGER NOT NULL, " +
                        "`isInQueue` INTEGER NOT NULL, " +
                        "`queueOrder` INTEGER NOT NULL, " +
                        "`publishedAt` TEXT, " +
                        "`publishedTimestamp` INTEGER, " +
                        "`feedUrl` TEXT, " +
                        "`duration` INTEGER, " +
                        "`finishedAt` INTEGER, " +
                        "`lastPlayedAt` INTEGER, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`sortTimestamp` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "INSERT INTO `articles_new` (" +
                        "`id`, `title`, `source`, `content`, `imageUrl`, `localImageUrl`, `url`, " +
                        "`progress`, `currentParagraphIndex`, `currentWordOffset`, `isFavorite`, " +
                        "`isFromFeed`, `isInInbox`, `isInQueue`, `queueOrder`, `publishedAt`, " +
                        "`publishedTimestamp`, `feedUrl`, `duration`, `finishedAt`, `lastPlayedAt`, " +
                        "`createdAt`, `sortTimestamp`) " +
                        "SELECT `id`, `title`, `source`, `content`, `imageUrl`, `localImageUrl`, " +
                        "`url`, `progress`, `currentParagraphIndex`, `currentWordOffset`, " +
                        "`isFavorite`, `isFromFeed`, `isInInbox`, `isInQueue`, `queueOrder`, " +
                        "`publishedAt`, `publishedTimestamp`, `feedUrl`, `duration`, `finishedAt`, " +
                        "`lastPlayedAt`, `createdAt`, `sortTimestamp` FROM `articles`",
                )
                db.execSQL("DROP TABLE `articles`")
                db.execSQL("ALTER TABLE `articles_new` RENAME TO `articles`")

                // Dropping the table also dropped its indices, so all of them are recreated with
                // the names Room generates for the new @Entity definition.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_isInQueue_queueOrder_sortTimestamp` " +
                        "ON `articles` (`isInQueue`, `queueOrder`, `sortTimestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_isFromFeed_sortTimestamp` " +
                        "ON `articles` (`isFromFeed`, `sortTimestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_isInInbox_sortTimestamp` " +
                        "ON `articles` (`isInInbox`, `sortTimestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_isFavorite_createdAt` " +
                        "ON `articles` (`isFavorite`, `createdAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_feedUrl_sortTimestamp` " +
                        "ON `articles` (`feedUrl`, `sortTimestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_articles_source_sortTimestamp` " +
                        "ON `articles` (`source`, `sortTimestamp`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_articles_url` " +
                        "ON `articles` (`url`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_articles_lastPlayedAt` ON `articles` (`lastPlayedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_articles_finishedAt` ON `articles` (`finishedAt`)")

                // EPUB covers used to be stored in `imageUrl` (a remote-URL field) even though the
                // value is a local file path. Now that it is read from `localImageUrl`, move the
                // existing rows so the orphaned-image prune does not delete every imported cover.
                db.execSQL(
                    "UPDATE `articles` SET `localImageUrl` = `imageUrl`, `imageUrl` = NULL " +
                        "WHERE `url` LIKE 'epub://%' AND `localImageUrl` IS NULL AND `imageUrl` IS NOT NULL",
                )
            }
        }

    /**
     * Tracks whether the article page was already fetched in search of a preview image. Existing
     * rows default to `false`, so the first refresh after upgrading gives their missing thumbnails
     * one lookup (bounded per refresh) instead of leaving them blank forever.
     */
    val migration20to21 =
        object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `articles` ADD COLUMN `imageLookupAttempted` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

    @Provides
    @Singleton
    fun provideAppDatabase(
        @ApplicationContext context: Context,
        securityManager: SecurityManager,
    ): AppDatabase = Room
        .databaseBuilder(
            context,
            AppDatabase::class.java,
            AppDatabase.DATABASE_NAME,
        ).openHelperFactory(PreparingOpenHelperFactory(securityManager))
        .addMigrations(migration16to17, migration17to18, migration18to19, migration19to20, migration20to21)
        // Schemas before 16 were never released and their Room schemas were not exported, so no
        // faithful migration path exists. Rather than crashing on `IllegalStateException`, wipe
        // and recreate the database for those legacy development installs. Real migrations must
        // still be provided for every schema from 16 onwards.
        .fallbackToDestructiveMigrationFrom(true, *LEGACY_UNSUPPORTED_SCHEMA_VERSIONS)
        .build()

    /**
     * Versions below [AppDatabase.MIN_SUPPORTED_VERSION] predate schema export and cannot be
     * migrated losslessly; allow Room to recreate the database for them.
     */
    private val LEGACY_UNSUPPORTED_SCHEMA_VERSIONS =
        (1 until AppDatabase.MIN_SUPPORTED_VERSION).toList().toIntArray()

    /**
     * Validates and repairs the on-disk database before it is opened, using the supplied passphrase.
     * It may encrypt or back up the whole database file, so it must never run on the main thread.
     * [PreparingOpenHelper] invokes it lazily just before the first open, which Room performs on a
     * background thread for suspend DAO calls.
     *
     * A file that does not start with the plaintext SQLite header is assumed to be encrypted with
     * the current key: it is handed straight to Room, so the key is derived only once instead of
     * twice (probing it open and then opening it again both run a full PBKDF2 derivation). A wrong
     * key or a corrupt file then fails at Room's open, where [PreparingOpenHelper] probes it and
     * only backs it up when the passphrase truly cannot read it.
     */
    fun prepareDatabaseFile(
        context: Context,
        passphrase: ByteArray,
    ) {
        System.loadLibrary("sqlcipher")
        val dbFile = context.getDatabasePath(AppDatabase.DATABASE_NAME)

        if (!dbFile.exists()) {
            android.util.Log.i("DatabaseModule", "No database file found. Creating new one.")
            return
        }

        if (!isPlaintextDatabase(dbFile)) {
            android.util.Log.i("DatabaseModule", "Encrypted database found. Opening it directly.")
            return
        }

        android.util.Log.i("DatabaseModule", "Unencrypted database found. Encrypting...")
        try {
            encryptDatabase(dbFile, passphrase)
            android.util.Log.i("DatabaseModule", "Database encrypted successfully.")
        } catch (e: Exception) {
            android.util.Log.e("DatabaseModule", "Failed to encrypt database", e)
            // This might happen if encryption fails mid-way, or file is weirdly formatted
            backupAndStartFresh(dbFile)
        }
    }

    /** The first 16 bytes of every plaintext SQLite database file. */
    private val plaintextSqliteHeader: ByteArray = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /**
     * SQLCipher never writes the plaintext header, so this cheap read distinguishes an unencrypted
     * database (which must be encrypted in place) from an encrypted one (which Room can open).
     */
    private fun isPlaintextDatabase(dbFile: File): Boolean = try {
        dbFile.inputStream().use { input ->
            val header = ByteArray(plaintextSqliteHeader.size)
            input.read(header) == header.size && header.contentEquals(plaintextSqliteHeader)
        }
    } catch (e: IOException) {
        android.util.Log.w("DatabaseModule", "Could not read the database header: ${e.message}")
        false
    }

    /**
     * Full read-only probe. SQLCipher opens the database lazily, so `SQLiteDatabase.isOpen` can be
     * `true` even when the key is wrong; reading a page forces header/key validation and throws on
     * mismatch. Only used on the failure path, where the extra PBKDF2 pass is acceptable.
     */
    private fun canOpenWithPassphrase(
        dbFile: File,
        passphrase: ByteArray,
    ): Boolean = try {
        net.zetetic.database.sqlcipher.SQLiteDatabase
            .openDatabase(
                dbFile.absolutePath,
                passphrase,
                null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,
                null,
            ).use { it.hasReadableSchema() }
    } catch (e: Exception) {
        android.util.Log.w("DatabaseModule", "Database probe failed: ${e.message}")
        false
    }

    private class PreparingOpenHelperFactory(
        private val securityManager: SecurityManager,
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper = PreparingOpenHelper(configuration, securityManager)
    }

    /**
     * Defers all SQLCipher/Keystore work until the database is actually opened. Room calls
     * `SupportSQLiteOpenHelper.Factory.create` and `setWriteAheadLoggingEnabled` on the main
     * thread during initialization, but only touches [writableDatabase]/[readableDatabase] on
     * the background query thread.
     */
    private class PreparingOpenHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration,
        private val securityManager: SecurityManager,
    ) : SupportSQLiteOpenHelper {
        private var delegate: SupportSQLiteOpenHelper? = null
        private var writeAheadLoggingEnabled: Boolean? = null
        private var recoveryAttempted = false

        @Synchronized
        private fun delegate(): SupportSQLiteOpenHelper {
            delegate?.let { return it }
            val passphrase = securityManager.getDatabaseEncryptionKey()
            prepareDatabaseFile(configuration.context, passphrase)
            return SupportOpenHelperFactory(passphrase)
                .create(configuration)
                .also { created ->
                    writeAheadLoggingEnabled?.let(created::setWriteAheadLoggingEnabled)
                    delegate = created
                }
        }

        override val databaseName: String?
            get() = configuration.name

        @Synchronized
        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            writeAheadLoggingEnabled = enabled
            delegate?.setWriteAheadLoggingEnabled(enabled)
        }

        override val writableDatabase: SupportSQLiteDatabase
            get() = openDatabaseWithRecovery { it.writableDatabase }

        override val readableDatabase: SupportSQLiteDatabase
            get() = openDatabaseWithRecovery { it.readableDatabase }

        /**
         * Room's first open is where a wrong key or a corrupt file surfaces now that
         * [prepareDatabaseFile] skips the probe. Verify with the full read-only probe before
         * touching the file: if the passphrase still reads the schema, the failure is something
         * else (a broken migration, a full disk) and must surface without deleting user data.
         */
        @Synchronized
        private fun openDatabaseWithRecovery(
            access: (SupportSQLiteOpenHelper) -> SupportSQLiteDatabase,
        ): SupportSQLiteDatabase {
            val helper = delegate()
            return try {
                access(helper)
            } catch (e: SQLException) {
                val passphrase = securityManager.getDatabaseEncryptionKey()
                val dbFile = configuration.context.getDatabasePath(databaseName ?: AppDatabase.DATABASE_NAME)
                if (recoveryAttempted || !dbFile.exists()) throw e

                // Release the failed handle before probing so its locks cannot make the probe
                // report a false negative.
                runCatching { helper.close() }
                delegate = null

                if (canOpenWithPassphrase(dbFile, passphrase)) {
                    // The passphrase still reads the schema, so this was not a key failure. Surface
                    // it instead of destroying user data.
                    throw e
                }

                recoveryAttempted = true
                android.util.Log.e(
                    "DatabaseModule",
                    "Database cannot be opened with the current passphrase. BACKING UP and starting fresh.",
                    e,
                )
                backupAndStartFresh(dbFile)
                access(delegate())
            }
        }

        @Synchronized
        override fun close() {
            delegate?.close()
        }
    }

    /**
     * SQLCipher opens the database lazily, so `SQLiteDatabase.isOpen` can be `true` even when the
     * provided key is wrong. Reading a page forces header/key validation and throws on mismatch.
     */
    private fun net.zetetic.database.sqlcipher.SQLiteDatabase.hasReadableSchema(): Boolean = rawQuery("SELECT count(*) FROM sqlite_schema", null).use { it.moveToFirst() }

    private fun backupAndStartFresh(dbFile: File) {
        val timestamp = System.currentTimeMillis()
        val bakFile = File(dbFile.path + ".bak_$timestamp")
        dbFile.renameTo(bakFile)
        File(dbFile.path + "-wal").let { if (it.exists()) it.renameTo(File(it.path + ".bak_$timestamp-wal")) }
        File(dbFile.path + "-shm").let { if (it.exists()) it.renameTo(File(it.path + ".bak_$timestamp-shm")) }
    }

    private fun encryptDatabase(
        dbFile: File,
        passphrase: ByteArray,
    ) {
        val tempDbFile = File(dbFile.parentFile, "temp_encrypt.db")
        if (tempDbFile.exists()) tempDbFile.delete()
        tempDbFile.parentFile?.mkdirs()
        tempDbFile.createNewFile()

        net.zetetic.database.sqlcipher.SQLiteDatabase
            .openDatabase(
                dbFile.absolutePath,
                "",
                null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                null,
            ).use { db ->
                val passphraseHex = passphrase.joinToString("") { "%02x".format(it) }
                // ATTACH does not support bound parameters, so the path must be escaped.
                val escapedTempPath = tempDbFile.absolutePath.replace("'", "''")
                db.rawExecSQL("ATTACH DATABASE '$escapedTempPath' AS encrypted KEY x'$passphraseHex';")
                db.rawExecSQL("SELECT sqlcipher_export('encrypted');")
                db.rawExecSQL("DETACH DATABASE encrypted;")
            }

        // Verify temp file exists and has content before replacing.
        if (!tempDbFile.exists() || tempDbFile.length() == 0L) {
            throw IllegalStateException("Encryption failed: temporary database is empty or missing")
        }

        // Swap atomically and reversibly: move the original aside, then move the
        // encrypted copy into place. If anything fails, restore the original.
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val backupFile = File(dbFile.path + ".old")
        if (backupFile.exists()) backupFile.delete()

        if (dbFile.exists() && !dbFile.renameTo(backupFile)) {
            throw IllegalStateException("Encryption failed: could not back up original database")
        }

        try {
            // Sidecars belong to the plaintext database and must not survive the swap.
            if (walFile.exists()) walFile.delete()
            if (shmFile.exists()) shmFile.delete()
            // renameTo is atomic for paths on the same filesystem and works on all API levels.
            if (!tempDbFile.renameTo(dbFile)) {
                throw IllegalStateException("Encryption failed: could not move encrypted database into place")
            }
        } catch (e: Exception) {
            if (dbFile.exists()) dbFile.delete()
            if (!backupFile.renameTo(dbFile)) {
                android.util.Log.e("DatabaseModule", "Failed to restore original database after encryption failure", e)
            }
            throw e
        }

        backupFile.delete()
    }

    @Provides
    fun provideArticleDao(database: AppDatabase): ArticleDao = database.articleDao()

    @Provides
    fun provideFeedDao(database: AppDatabase): FeedDao = database.feedDao()

    @Provides
    fun provideTtsModelDao(database: AppDatabase): TtsModelDao = database.ttsModelDao()
}
