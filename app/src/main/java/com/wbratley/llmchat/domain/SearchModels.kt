package com.wbratley.llmchat.domain

import kotlinx.serialization.Serializable

/** Which web tool a fenced block, event, or log row refers to. */
enum class ToolKind {
    /** General web search (SearXNG). */
    SEARCH,

    /** Spectrum news (live RSS feeds, clustered). */
    NEWS
}

/** A web search result shown to the model: a pointer only, never page bodies. */
@Serializable
data class SearchResult(val title: String, val url: String, val snippet: String?)

/**
 * One web tool call the model issued. Persisted per conversation
 * (search_events) and rendered on the assistant message that issued it.
 *
 * For [ToolKind.NEWS], [query] is the topic ("", for the overview, meaning
 * "today's top stories") and [results] is the cluster articles flattened
 * with their outlet in [SearchResult.snippet] ("Outlet [lean] …").
 */
data class SearchEvent(
    val query: String,
    val status: MessageStatus,
    /** Results actually shown to the model (after domain filtering). */
    val results: List<SearchResult>,
    val kind: ToolKind = ToolKind.SEARCH
)

/**
 * Per-request web settings, kept per-call so the UI can change them
 * mid-session and tests can vary them.
 */
data class SearchSettings(
    val endpoint: String,
    val maxResults: Int,
    val allowedDomains: List<String>,
    val blockedDomains: List<String>,
    val newsEndpoint: String = ""
) {
    /** General search is available only when an endpoint is configured. */
    val searchAvailable: Boolean get() = endpoint.isNotBlank()

    /**
     * Spectrum news is available only when an endpoint is configured. Empty
     * (the default) means news is off; search-only setups pass nothing.
     */
    val newsAvailable: Boolean get() = newsEndpoint.isNotBlank()

    /** At least one web tool is available. */
    val enabled: Boolean get() = searchAvailable || newsAvailable

    companion object {
        /**
         * Validates a tool endpoint URL. Blank means "tool off" and is
         * valid; otherwise the value must be an http(s) URL with a
         * non-empty host. Returns null when valid, else a short message
         * for the UI.
         */
        fun endpointIssue(raw: String): String? {
            val url = raw.trim()
            if (url.isEmpty()) return null
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return "Must start with http:// or https://"
            }
            val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
            if (host.isEmpty()) return "Must include a host"
            return null
        }
    }
}

/**
 * Domain allow/block filtering for search results, applied before the
 * results reach the model. Matching is exact-host or subdomain (suffix)
 * match on the lower-case host; an empty allow-list allows everything.
 *
 * Configured entries are normalised on construction (lower-cased,
 * scheme/path/port stripped, blanks dropped) so `BBC.co.uk` matches
 * `bbc.co.uk` and `https://bbc.co.uk/` is treated as `bbc.co.uk`.
 */
class SearchPolicy(allowedDomains: Collection<String> = emptyList(), blockedDomains: Collection<String> = emptyList()) {
    private val allowedDomains: Set<String> = normalised(allowedDomains)
    private val blockedDomains: Set<String> = normalised(blockedDomains)

    fun filter(results: List<SearchResult>): List<SearchResult> = results.filter { hostAllowed(host(it.url)) }

    private fun hostAllowed(host: String?): Boolean {
        if (host == null) return false
        if (blockedDomains.any { host == it || host.endsWith(".$it") }) return false
        if (allowedDomains.isEmpty()) return true
        return allowedDomains.any { host == it || host.endsWith(".$it") }
    }

    private fun host(url: String): String? = runCatching {
        require(url.startsWith("http://") || url.startsWith("https://"))
        url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
    }.getOrNull()

    private fun normalised(entries: Collection<String>): Set<String> =
        entries.mapNotNull { normalizeDomain(it) }.toSet()

    companion object {
        /**
         * Normalises a user-entered domain entry: trims, lower-cases, strips
         * a scheme, path, query and port, and a trailing dot.
         *
         * @return the bare host, or null when the entry has no host (blank,
         *         `http://:8080`, `/path`, …).
         */
        fun normalizeDomain(raw: String): String? {
            var host = raw.trim().lowercase()
            if (host.isEmpty()) return null
            if (host.contains("://")) host = host.substringAfter("://")
            host = host.substringBefore('/').substringBefore('?').substringBefore(':').trimEnd('.')
            return host.takeIf { it.isNotEmpty() }
        }
    }
}
