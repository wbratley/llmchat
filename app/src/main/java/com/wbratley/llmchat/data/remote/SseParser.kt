package com.wbratley.llmchat.data.remote

/**
 * Incremental Server-Sent Events (SSE) parser.
 *
 * Feed it decoded UTF-8 text in arbitrary chunks ([addChunk]); it returns the
 * completed event data payloads. Handles the SSE line rules:
 * - lines end with `\n`, `\r\n` or a bare `\r`
 * - `data:` fields (with or without the single leading space) accumulate into
 *   one event; multiple `data:` lines join with `\n`
 * - an empty line dispatches the event
 * - lines starting with `:` are comments (keep-alives) and are ignored
 * - `event:`, `id:` and `retry:` lines are consumed and ignored
 *
 * No OkHttp/Android dependencies: fully testable on the JVM.
 */
class SseParser {
    private val pendingLine = StringBuilder()
    private val dataLines = mutableListOf<String>()
    private var pendingCr = false

    /** Feeds one chunk of decoded text; returns newly completed data payloads. */
    fun addChunk(text: String): List<String> {
        val events = mutableListOf<String>()
        for (ch in text) {
            when {
                ch == '\n' -> {
                    // A bare \n, or the \n of a \r\n pair: either way it is
                    // exactly one line break (a pending bare \r was already
                    // finalised as a break, so nothing to undo).
                    events += processLine()
                }

                ch == '\r' -> {
                    // A bare \r may be a line break; it becomes final only if
                    // the next character is not \n. A second \r means the
                    // first was a standalone break.
                    if (pendingCr) events += processLine()
                    pendingCr = true
                }

                else -> {
                    if (pendingCr) events += processLine()
                    pendingLine.append(ch)
                }
            }
        }
        return events
    }

    /**
     * Call once the transport reports EOF. Resolves a trailing `\r` and
     * dispatches a pending event that was not terminated by an empty line
     * (some servers omit the final blank line).
     */
    fun flush(): List<String> {
        val events = mutableListOf<String>()
        if (pendingCr || pendingLine.isNotEmpty()) {
            events += processLine()
        }
        events += dispatchIfAny()
        return events
    }

    private fun processLine(): List<String> {
        val line = pendingLine.toString()
        pendingLine.clear()
        pendingCr = false
        if (line.isEmpty()) return dispatchIfAny()
        if (line.startsWith(":")) return emptyList()
        val colon = line.indexOf(':')
        if (colon < 0) return emptyList()
        val field = line.substring(0, colon)
        var value = line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        if (field == "data") dataLines += value
        return emptyList()
    }

    private fun dispatchIfAny(): List<String> {
        if (dataLines.isEmpty()) return emptyList()
        val payload = dataLines.joinToString("\n")
        dataLines.clear()
        return listOf(payload)
    }
}
