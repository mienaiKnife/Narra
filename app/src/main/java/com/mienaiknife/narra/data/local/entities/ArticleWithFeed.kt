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
package com.mienaiknife.narra.data.local.entities

import androidx.room.Embedded
import androidx.room.Relation
import com.mienaiknife.narra.domain.models.Article

data class ArticleWithFeed(
    @Embedded val article: ArticleEntity,
    @Relation(
        parentColumn = "feedUrl",
        entityColumn = "url",
    )
    val feed: FeedEntity?,
)

fun ArticleWithFeed.toDomainModel(): Article = article.toDomainModel(
    feedImageUrl = feed?.imageUrl,
    sourceOverride = if (article.isFromFeed) feed?.title else null,
)

/**
 * Column list shared by the list-screen queries in [com.mienaiknife.narra.data.local.dao.ArticleDao].
 *
 * The `content` column is deliberately absent: list screens render metadata only, and pulling the
 * full HTML into every cursor window and [Article] object made those queries both slow and
 * memory-hungry. [hasContent] is computed in SQL instead so callers can still tell whether the
 * body is available without reading it. `feeds` is joined on `feedUrl` and its columns are aliased
 * so they cannot collide with the article's own `title`/`imageUrl`.
 */
internal const val ARTICLE_SUMMARY_COLUMNS =
    "articles.id AS id, " +
        "articles.title AS title, " +
        "articles.source AS source, " +
        "articles.imageUrl AS imageUrl, " +
        "articles.localImageUrl AS localImageUrl, " +
        "articles.url AS url, " +
        "articles.progress AS progress, " +
        "articles.currentParagraphIndex AS currentParagraphIndex, " +
        "articles.currentWordOffset AS currentWordOffset, " +
        "articles.isFavorite AS isFavorite, " +
        "articles.isFromFeed AS isFromFeed, " +
        "articles.isInInbox AS isInInbox, " +
        "articles.isInQueue AS isInQueue, " +
        "articles.queueOrder AS queueOrder, " +
        "articles.publishedAt AS publishedAt, " +
        "articles.publishedTimestamp AS publishedTimestamp, " +
        "articles.feedUrl AS feedUrl, " +
        "articles.duration AS duration, " +
        "articles.finishedAt AS finishedAt, " +
        "articles.lastPlayedAt AS lastPlayedAt, " +
        "articles.createdAt AS createdAt, " +
        "articles.sortTimestamp AS sortTimestamp, " +
        "(articles.content IS NOT NULL AND articles.content <> '') AS hasContent, " +
        "feeds.imageUrl AS feedImageUrl, " +
        "feeds.title AS feedTitle"

/**
 * Lightweight row returned by list queries. It carries everything a list screen needs but not
 * [ArticleEntity.content], so the HTML body never leaves the database for those screens.
 */
data class ArticleSummary(
    val id: String,
    val title: String,
    val source: String,
    val imageUrl: String?,
    val localImageUrl: String?,
    val url: String?,
    val progress: Float,
    val currentParagraphIndex: Int,
    val currentWordOffset: Int,
    val isFavorite: Boolean,
    val isFromFeed: Boolean,
    val isInInbox: Boolean,
    val isInQueue: Boolean,
    val queueOrder: Int,
    val publishedAt: String?,
    val publishedTimestamp: Long?,
    val feedUrl: String?,
    val duration: Long?,
    val finishedAt: Long?,
    val lastPlayedAt: Long?,
    val createdAt: Long,
    val sortTimestamp: Long,
    val hasContent: Boolean,
    val feedImageUrl: String?,
    val feedTitle: String?,
)

fun ArticleSummary.toDomainModel(): Article = Article(
    id = id,
    title = title,
    source = if (isFromFeed) feedTitle ?: source else source,
    publishedAt = publishedAt,
    content = "",
    hasContent = hasContent,
    imageUrl = imageUrl,
    localImageUrl = localImageUrl,
    feedImageUrl = feedImageUrl,
    url = url,
    feedUrl = feedUrl,
    progress = progress,
    currentParagraphIndex = currentParagraphIndex,
    currentWordOffset = currentWordOffset,
    isFavorite = isFavorite,
    isFromFeed = isFromFeed,
    isInQueue = isInQueue,
    isInInbox = isInInbox,
    queueOrder = queueOrder,
    publishedTimestamp = publishedTimestamp,
    duration = duration,
    lastPlayedAt = lastPlayedAt,
)
