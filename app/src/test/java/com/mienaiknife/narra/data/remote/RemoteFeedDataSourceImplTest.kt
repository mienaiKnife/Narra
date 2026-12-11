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
package com.mienaiknife.narra.data.remote

import com.prof18.rssparser.RssParser
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

class RemoteFeedDataSourceImplTest {
    private val rssParser: RssParser = mock()

    private fun dataSource(client: OkHttpClient): RemoteFeedDataSourceImpl = RemoteFeedDataSourceImpl(rssParser, client)

    private fun client(
        code: Int = 200,
        body: String = "",
        onRequest: () -> Unit = {},
    ): OkHttpClient = OkHttpClient
        .Builder()
        .addInterceptor { chain ->
            onRequest()
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Error")
                .body(body.toResponseBody("text/html".toMediaType()))
                .build()
        }.build()

    @Test
    fun `fetchArticleImageUrl returns the og image from the page prefix`() = runBlocking {
        val html =
            """
            <html>
                <head><meta property="og:image" content="https://cdn.example.com/cover.jpg"></head>
                <body>Article body</body>
            </html>
            """.trimIndent()

        val result = dataSource(client(body = html)).fetchArticleImageUrl("https://example.com/article")

        assertEquals("https://cdn.example.com/cover.jpg", result.getOrThrow())
    }

    @Test
    fun `fetchArticleImageUrl treats a missing page as no image`() = runBlocking {
        val result = dataSource(client(code = 404)).fetchArticleImageUrl("https://example.com/gone")

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }

    @Test
    fun `fetchArticleImageUrl treats a blocked page as no image`() = runBlocking {
        val result = dataSource(client(code = 403)).fetchArticleImageUrl("https://example.com/blocked")

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }

    @Test
    fun `fetchArticleImageUrl reports a server error so it can be retried`() = runBlocking {
        val result = dataSource(client(code = 503)).fetchArticleImageUrl("https://example.com/article")

        assertTrue(result.isFailure)
    }

    @Test
    fun `fetchArticleImageUrl refuses a private host without a request`() = runBlocking {
        var requested = false
        val result =
            dataSource(client(onRequest = { requested = true }))
                .fetchArticleImageUrl("http://127.0.0.1/private")

        assertFalse("A private host must never be requested", requested)
        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
    }
}
