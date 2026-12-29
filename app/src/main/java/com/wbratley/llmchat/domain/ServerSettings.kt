package com.wbratley.llmchat.domain

/**
 * Per-request server connection settings. Kept per-call (not global) so
 * the UI can switch server/model mid-session and tests can vary it.
 */
data class ServerSettings(
    val serverUrl: String,
    val model: String,
    val apiKey: String?,
    /**
     * Whether the server itself parses the model's native tool calls
     * (llama.cpp's server-side tool-call parser).
     *
     * false (default): the app sends `tool_choice: "none"` so the server
     * cannot intercept tool calls and the fenced tool protocol stays clean.
     * true: the app sends no `tool_choice` (some OpenAI-compatible servers
     * reject `tool_choice` without `tools`); the client copes with whatever
     * the server's parser does to the stream.
     */
    val serverToolCalls: Boolean = false
) {
    companion object {
        /**
         * Normalizes a user-entered server URL for storage/display.
         *
         * Accepts `host:port` (assumed `http://`), strips whitespace and
         * trailing slashes, and preserves an explicit `https://`.
         * Returns null when the input has no usable host.
         */
        fun normalizeUrl(raw: String): String? {
            var url = raw.trim()
            if (url.isEmpty()) return null
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "http://$url"
            }
            // The host (up to the port) must be non-empty: `http://:8080`
            // has a port but no host.
            val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':')
            if (host.isEmpty()) return null
            return url.trimEnd('/')
        }
    }
}
