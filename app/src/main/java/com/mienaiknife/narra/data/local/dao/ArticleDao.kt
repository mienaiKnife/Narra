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
package com.mienaiknife.narra.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.mienaiknife.narra.data.local.entities.ARTICLE_SUMMARY_COLUMNS
import com.mienaiknife.narra.data.local.entities.ArticleEntity
import com.mienaiknife.narra.data.local.entities.ArticleSummary
import com.mienaiknife.narra.data.local.entities.ArticleWithFeed
import kotlinx.coroutines.flow.Flow

@Dao
interface ArticleDao {
    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.isInQueue = 1 ORDER BY articles.queueOrder ASC, articles.sortTimestamp ASC",
    )
    fun getQueueArticles(): Flow<List<ArticleSummary>>

    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.lastPlayedAt IS NOT NULL OR articles.finishedAt IS NOT NULL " +
            "ORDER BY COALESCE(articles.lastPlayedAt, articles.finishedAt) DESC",
    )
    fun getHistoryArticles(): Flow<List<ArticleSummary>>

    @Transaction
    @Query("SELECT * FROM articles ORDER BY sortTimestamp DESC")
    fun getAllArticles(): Flow<List<ArticleWithFeed>>

    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.isInInbox = 1 AND articles.isInQueue = 0 ORDER BY articles.sortTimestamp DESC",
    )
    fun getInboxArticles(): Flow<List<ArticleSummary>>

    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.isFavorite = 1 ORDER BY articles.createdAt DESC",
    )
    fun getFavoriteArticles(): Flow<List<ArticleSummary>>

    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.source = :source ORDER BY articles.sortTimestamp DESC",
    )
    fun getArticlesBySource(source: String): Flow<List<ArticleSummary>>

    @Query(
        "SELECT $ARTICLE_SUMMARY_COLUMNS FROM articles " +
            "LEFT JOIN feeds ON articles.feedUrl = feeds.url " +
            "WHERE articles.feedUrl = :feedUrl ORDER BY articles.sortTimestamp DESC",
    )
    fun getArticlesByFeedUrl(feedUrl: String): Flow<List<ArticleSummary>>

    @Transaction
    @Query("SELECT * FROM articles WHERE title LIKE '%' || :query || '%' OR source LIKE '%' || :query || '%' ORDER BY sortTimestamp DESC")
    fun searchArticles(query: String): Flow<List<ArticleWithFeed>>

    @Transaction
    @Query("SELECT * FROM articles WHERE id = :id")
    suspend fun getArticleWithFeedById(id: String): ArticleWithFeed?

    @Query("SELECT * FROM articles WHERE id = :id")
    suspend fun getArticleById(id: String): ArticleEntity?

    @Query("SELECT * FROM articles WHERE url = :url LIMIT 1")
    suspend fun getArticleByUrl(url: String): ArticleEntity?

    @Query("SELECT * FROM articles WHERE url IN (:urls)")
    suspend fun getArticlesByUrls(urls: List<String>): List<ArticleEntity>

    @Query("SELECT localImageUrl FROM articles WHERE localImageUrl IS NOT NULL")
    suspend fun getAllLocalImageUrls(): List<String>

    @Query("SELECT * FROM articles")
    suspend fun getAllArticleEntities(): List<ArticleEntity>

    @Query("SELECT COUNT(*) FROM articles WHERE feedUrl = :feedUrl")
    suspend fun getArticleCountByFeedUrl(feedUrl: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArticle(article: ArticleEntity)

    @Query("DELETE FROM articles WHERE id = :id")
    suspend fun deleteArticleById(id: String)

    @Query("UPDATE articles SET isInQueue = 0, content = NULL WHERE id = :id")
    suspend fun removeFromQueue(id: String)

    @Query("UPDATE articles SET localImageUrl = :localImageUrl WHERE id = :id")
    suspend fun updateLocalImageUrl(
        id: String,
        localImageUrl: String,
    )

    /**
     * Stores a preview image discovered on the article page. The optional local copy is left
     * untouched when the download failed, so Coil still has the remote URL to render.
     */
    @Query(
        "UPDATE articles SET imageUrl = :imageUrl, " +
            "localImageUrl = COALESCE(:localImageUrl, localImageUrl), " +
            "imageLookupAttempted = 1 WHERE id = :id",
    )
    suspend fun updateArticleImage(
        id: String,
        imageUrl: String,
        localImageUrl: String?,
    )

    /** Records a definitive "no image on the page" result so it is not fetched on every refresh. */
    @Query("UPDATE articles SET imageLookupAttempted = 1 WHERE id = :id")
    suspend fun markImageLookupAttempted(id: String)

    @Query("SELECT COALESCE(MAX(queueOrder), -1) + 1 FROM articles WHERE isInQueue = 1")
    suspend fun getNextQueueOrder(): Int

    @Query(
        "UPDATE articles SET isInQueue = 1, isInInbox = 0, queueOrder = (SELECT COALESCE(MAX(queueOrder), -1) + 1 FROM articles WHERE isInQueue = 1), finishedAt = NULL, progress = (CASE WHEN progress >= 1.0 THEN 0.0 ELSE progress END), currentParagraphIndex = (CASE WHEN progress >= 1.0 THEN 0 ELSE currentParagraphIndex END), currentWordOffset = (CASE WHEN progress >= 1.0 THEN 0 ELSE currentWordOffset END) WHERE id = :id",
    )
    suspend fun addToQueue(id: String)

    @Query(
        "UPDATE articles SET isInQueue = 0, isInInbox = 0, progress = 1.0, finishedAt = :finishedAt, lastPlayedAt = :finishedAt, content = NULL WHERE id = :id",
    )
    suspend fun markAsFinished(
        id: String,
        finishedAt: Long = System.currentTimeMillis(),
    )

    @Query("UPDATE articles SET progress = 0.0, finishedAt = NULL, currentParagraphIndex = 0, currentWordOffset = 0 WHERE id = :id")
    suspend fun markAsUnplayed(id: String)

    @Query("UPDATE articles SET progress = :progress, currentParagraphIndex = :paragraphIndex, currentWordOffset = :wordOffset, duration = COALESCE(:duration, duration), lastPlayedAt = :timestamp WHERE id = :id")
    suspend fun updateArticleProgress(
        id: String,
        progress: Float,
        paragraphIndex: Int,
        wordOffset: Int,
        duration: Long?,
        timestamp: Long,
    )

    @Query(
        "UPDATE articles SET isInQueue = 0, isInInbox = 0, progress = 1.0, finishedAt = :finishedAt, lastPlayedAt = :finishedAt, content = NULL WHERE feedUrl = :feedUrl",
    )
    suspend fun markAllAsPlayedInFeed(
        feedUrl: String,
        finishedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        "UPDATE articles SET progress = 0.0, finishedAt = NULL, currentParagraphIndex = 0, currentWordOffset = 0 WHERE feedUrl = :feedUrl",
    )
    suspend fun markAllAsUnplayedInFeed(feedUrl: String)

    @Transaction
    suspend fun clearHistory() {
        deleteFinishedNonQueue()
        resetHistoryInQueue()
    }

    @Query("DELETE FROM articles WHERE isInQueue = 0 AND (finishedAt IS NOT NULL OR lastPlayedAt IS NOT NULL)")
    suspend fun deleteFinishedNonQueue()

    @Query("UPDATE articles SET finishedAt = NULL, lastPlayedAt = NULL WHERE isInQueue = 1")
    suspend fun resetHistoryInQueue()

    @Query("DELETE FROM articles WHERE isInQueue = 0 AND isInInbox = 0 AND isFromFeed = 1")
    suspend fun clearInbox()

    @Query("UPDATE articles SET isInQueue = 0, content = NULL")
    suspend fun clearQueue()

    @Update
    suspend fun updateArticles(articles: List<ArticleEntity>)

    @Query("UPDATE articles SET queueOrder = :order WHERE id = :id")
    suspend fun updateQueueOrder(
        id: String,
        order: Int,
    )

    @Transaction
    suspend fun updateQueueOrders(orders: List<Pair<String, Int>>) {
        orders.forEach { (id, order) -> updateQueueOrder(id, order) }
    }

    @Query("UPDATE articles SET isFavorite = NOT isFavorite WHERE id = :id")
    suspend fun toggleFavorite(id: String)

    @Query("DELETE FROM articles")
    suspend fun deleteAllArticles()

    @Query("DELETE FROM articles WHERE isFromFeed = 1")
    suspend fun deleteAllArticlesFromFeeds()

    @Query("DELETE FROM articles WHERE feedUrl = :feedUrl AND isFromFeed = 1 AND isInQueue = 0")
    suspend fun deleteArticlesByFeedUrlFromInbox(feedUrl: String)

    @Query("UPDATE articles SET duration = :duration WHERE id = :id")
    suspend fun updateArticleDuration(
        id: String,
        duration: Long,
    )

    @Query(
        "UPDATE articles SET content = NULL WHERE isFromFeed = 1 AND isFavorite = 0 AND isInQueue = 0 AND lastPlayedAt IS NULL AND finishedAt IS NULL AND sortTimestamp < :minTimestamp AND content IS NOT NULL",
    )
    suspend fun pruneOldArticleContent(minTimestamp: Long)
}
