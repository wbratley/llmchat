package com.wbratley.llmchat.domain

/**
 * Executes a web search.
 *
 * Flood-gate contract: implementations may contact ONLY the given
 * [endpoint] — the model can influence the query string, never the host.
 * Throws on failure; the repository records the failed search.
 */
interface WebSearcher {
    suspend fun search(endpoint: String, query: String, maxResults: Int): List<SearchResult>
}
