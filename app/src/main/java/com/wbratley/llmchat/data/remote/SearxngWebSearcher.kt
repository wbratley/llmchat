package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.WebSearcher
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * [WebSearcher] against a SearXNG instance (`/search?format=json`).
 *
 * Flood-gate: the only host contacted is the [endpoint] passed per call;
 * the query is URL-encoded and travels as a single query parameter.
 * No page bodies are requested — SearXNG returns titles/urls/snippets.
 *
 * The JSON API has no result-count parameter, so [maxResults] is applied
 * client-side ([List.take]) after the response arrives.
 */
class SearxngWebSearcher(private val client: OkHttpClient, private val json: Json = Json { ignoreUnknownKeys = true }) :
    WebSearcher {

    override suspend fun search(endpoint: String, query: String, maxResults: Int): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.trimEnd('/')}/search".toHttpUrlOrNull()
                ?.newBuilder()
                ?.apply {
                    addQueryParameter("format", "json")
                    addQueryParameter("q", query)
                }?.build()
                ?: throw IOException("Bad search endpoint URL: $endpoint")
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body?.string()
                    ?: throw IOException("Empty response from search endpoint")
                json.decodeFromString(SearchResponse.serializer(), body)
                    .results.take(maxResults)
                    .map { it.toDomain() }
            }
        }
}

@Serializable
internal data class SearchResponse(val results: List<SearchResultDto> = emptyList())

@Serializable
internal data class SearchResultDto(val title: String = "", val url: String = "", val content: String? = null) {
    fun toDomain() = SearchResult(title = title, url = url, snippet = content)
}
