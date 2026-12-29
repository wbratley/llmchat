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
     * Use native function calling (OpenAI `tools`): the app declares its web
     * tools to the server and the model calls them natively — the server
     * parses the call, so nothing depends on the model formatting a fenced
     * block. On by default; llama.cpp and OpenAI-compatible servers with tool
     * support accept it, and the app falls back to its text protocol
     * automatically when a server rejects `tools`. Off forces the text
     * protocol (fenced blocks in the content) everywhere.
     */
    val nativeToolCalls: Boolean = true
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
