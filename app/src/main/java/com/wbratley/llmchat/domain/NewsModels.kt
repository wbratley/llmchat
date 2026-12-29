package com.wbratley.llmchat.domain

/** One news article from the spectrum feeds: a pointer, never a page body. */
data class NewsArticle(
    val outlet: String,
    /** The outlet's position on the spectrum ("left" … "right"). */
    val lean: String,
    val title: String,
    val url: String,
    val summary: String?
)

/** Articles covering the same event, from one or more outlets. */
data class NewsCluster(val articles: List<NewsArticle>)

/**
 * Fetches live news clusters from the spectrum-news endpoint (newsbox).
 *
 * Flood-gate contract: implementations may contact ONLY the given
 * [endpoint] — the model can influence the topic and the limit, never the
 * host. Throws on failure; the repository records the failed event.
 */
interface NewsFetcher {
    suspend fun news(endpoint: String, topic: String, limit: Int): List<NewsCluster>
}
