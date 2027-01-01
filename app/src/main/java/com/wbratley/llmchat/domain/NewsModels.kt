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

/** A set of outlets the news service can serve (e.g. spectrum, tech, world). */
data class NewsGroup(val id: String, val name: String, val description: String) {
    companion object {
        /** What the app assumes when the service cannot list its groups. */
        val SPECTRUM = NewsGroup("spectrum", "UK political spectrum", "Ten UK outlets, left to right.")
    }
}

/**
 * Fetches live news clusters from the spectrum-news endpoint (newsbox).
 *
 * Flood-gate contract: implementations may contact ONLY the given
 * [endpoint] — the model can influence the topic and the limit, never the
 * host. Throws on failure; the repository records the failed event.
 */
interface NewsFetcher {
    /**
     * [group] selects the outlet group (service default: `spectrum`); [hours]
     * is the look-back window (null = the service's default: a day for top
     * stories, two weeks for a topic).
     */
    suspend fun news(
        endpoint: String,
        topic: String,
        limit: Int,
        group: String = NewsGroup.SPECTRUM.id,
        hours: Int? = null
    ): List<NewsCluster>

    /** The outlet groups the service can serve. */
    suspend fun groups(endpoint: String): List<NewsGroup>
}
