package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.NewsArticle
import com.wbratley.llmchat.domain.NewsCluster
import com.wbratley.llmchat.domain.NewsFetcher
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * [NewsFetcher] against the newsbox service (`GET /news`).
 *
 * Flood-gate: the only host contacted is the [endpoint] passed per call;
 * topic/limit travel as URL-encoded query parameters. No page bodies are
 * requested — the service returns clustered headline pointers.
 */
class NewsBoxClient(private val client: OkHttpClient, private val json: Json = Json { ignoreUnknownKeys = true }) :
    NewsFetcher {

    override suspend fun news(endpoint: String, topic: String, limit: Int): List<NewsCluster> =
        withContext(Dispatchers.IO) {
            val builder = "${endpoint.trimEnd('/')}/news".toHttpUrlOrNull()?.newBuilder()
            builder?.addQueryParameter("limit", limit.toString())
            if (topic.isNotBlank()) {
                builder?.addQueryParameter("topic", topic)
            }
            val url = builder?.build() ?: throw IOException("Bad news endpoint URL: $endpoint")
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body?.string()
                    ?: throw IOException("Empty response from news endpoint")
                json.decodeFromString(NewsResponse.serializer(), body).clusters.map { it.toDomain() }
            }
        }
}

@Serializable
internal data class NewsResponse(val clusters: List<NewsClusterDto> = emptyList())

@Serializable
internal data class NewsClusterDto(val articles: List<NewsArticleDto> = emptyList()) {
    fun toDomain() = NewsCluster(articles.map { it.toDomain() })
}

@Serializable
internal data class NewsArticleDto(
    val outlet: String = "",
    val lean: String = "",
    val title: String = "",
    val url: String = "",
    val summary: String? = null
) {
    fun toDomain() = NewsArticle(outlet = outlet, lean = lean, title = title, url = url, summary = summary)
}
