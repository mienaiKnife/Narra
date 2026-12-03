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

import com.mienaiknife.narra.domain.repository.ArticleRepository
import com.mienaiknife.narra.domain.repository.ContentRepository
import com.mienaiknife.narra.domain.repository.FeedRepository
import com.mienaiknife.narra.domain.repository.ImportExportRepository
import java.io.InputStream
import javax.inject.Inject

/**
 * Composite repository over the three specialized repositories. Each interface is covered by
 * interface delegation; only behaviour that spans more than one of them is implemented here.
 */
class ContentRepositoryImpl
@Inject
constructor(
    private val articleRepository: ArticleRepositoryImpl,
    private val feedRepository: FeedRepositoryImpl,
    private val importExportRepository: ImportExportRepositoryImpl,
) : ContentRepository,
    ArticleRepository by articleRepository,
    FeedRepository by feedRepository,
    ImportExportRepository by importExportRepository {
    override suspend fun importOpml(inputStream: InputStream): Result<Int> {
        val result = importExportRepository.importOpml(inputStream)
        if (result.isSuccess && result.getOrThrow() > 0) {
            refreshFeeds()
        }
        return result
    }
}
