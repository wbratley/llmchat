package com.wbratley.llmchat.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Streaming state machine that splits model output into visible text and
 * web-tool calls.
 *
 * Protocol (only active when web search is enabled for the conversation):
 * when the model wants a tool it emits exactly one fenced block
 *
 * ```
 * ```search
 * {"query": "…", "max_results": 5}
 * ```
 *
 * (general web search) or
 *
 * ```
 * ```news
 * {"topic": "…", "limit": 5}
 * ```
 *
 * (spectrum news), and stops. The block content is withheld (never shown
 * in the UI), parsed as JSON, and emitted as [Output.ToolCall]; everything
 * outside the fence is emitted as [Output.Text] in stream order.
 *
 * Feed [accept] token-by-token (arbitrary chunking); a fence may straddle
 * chunk boundaries. A fence still open when the stream ends, or a fence
 * whose content is not a valid tool call, marks the stream [Outcome.Malformed]
 * (the caller fails the message).
 */
class WebToolDetector {
    enum class Outcome { Complete, Malformed }

    sealed interface Output {
        /** Visible answer text, in stream order. */
        data class Text(val text: String) : Output

        /** A complete, valid tool call (general search or spectrum news). */
        data class ToolCall(val kind: ToolKind, val query: String, val maxResults: Int) : Output
    }

    private data class Opener(val text: String, val kind: ToolKind)

    private val openers =
        listOf(
            Opener("```search", ToolKind.SEARCH),
            Opener("```news", ToolKind.NEWS)
        )

    private val json = Json { ignoreUnknownKeys = true }
    private var pending = ""
    private var inFence = false
    private var fenceKind: ToolKind? = null
    private var malformed = false

    val outcome: Outcome get() = if (malformed || inFence) Outcome.Malformed else Outcome.Complete

    /** Accepts the next model chunk; returns visible text and/or tool calls. */
    fun accept(chunk: String): List<Output> {
        if (chunk.isEmpty()) return emptyList()
        pending += chunk
        val outputs = mutableListOf<Output>()
        while (true) {
            if (inFence) {
                if (pending.length > MAX_FENCE_CHARS) {
                    // Fence content grew past any sane JSON call: go malformed.
                    malformed = true
                    inFence = false
                    pending = ""
                    break
                }
                val close = pending.indexOf(CLOSE)
                if (close < 0) break
                val kind = fenceKind!!
                fenceKind = null
                val block = pending.substring(0, close)
                pending = pending.substring(close + CLOSE.length)
                inFence = false
                val call = parseBlock(kind, block)
                if (call == null) {
                    malformed = true
                } else {
                    outputs += Output.ToolCall(kind, call.first, call.second)
                }
            } else {
                val open = openerAt(pending) ?: run {
                    val safe = safePrefixLength(pending)
                    if (safe > 0) {
                        outputs += Output.Text(pending.substring(0, safe))
                        pending = pending.substring(safe)
                    }
                    break
                }
                if (open.first > 0) outputs += Output.Text(pending.substring(0, open.first))
                fenceKind = open.second.kind
                pending = pending.substring(open.first + open.second.text.length)
                inFence = true
            }
        }
        return outputs
    }

    /**
     * The earliest valid fence opener (either tool) in [text], as
     * (index, opener). An opener must sit at the start of the text or right
     * after a newline, followed by a line break (the JSON comes on the next
     * line).
     */
    private fun openerAt(text: String): Pair<Int, Opener>? {
        var best: Pair<Int, Opener>? = null
        for (opener in openers) {
            var from = 0
            while (true) {
                val idx = text.indexOf(opener.text, from)
                if (idx < 0) break
                val atLineStart = idx == 0 || text[idx - 1] == '\n'
                val after = text.getOrNull(idx + opener.text.length) ?: '\n'
                if (atLineStart && (after == '\n' || after == '\r' || after == ' ' || after == '\t')) {
                    if (best == null || idx < best.first) best = idx to opener
                    break
                }
                from = idx + 1
            }
        }
        return best
    }

    /**
     * Length of the longest prefix of [text] that is safe to emit: the
     * remainder is a suffix that could still grow into a fence opener.
     */
    private fun safePrefixLength(text: String): Int {
        val maxLen = minOf(text.length, openers.maxOf { it.text.length })
        for (len in maxLen downTo 1) {
            val suffix = text.substring(text.length - len)
            if (OPENERS.any { it.startsWith(suffix) }) {
                return text.length - len
            }
        }
        return text.length
    }

    private fun parseBlock(kind: ToolKind, block: String): Pair<String, Int>? {
        val trimmed = block.trim()
        if (trimmed.isEmpty()) return null
        return when (kind) {
            ToolKind.SEARCH -> parseSearch(trimmed)
            ToolKind.NEWS -> parseNews(trimmed)
        }
    }

    private fun parseSearch(text: String): Pair<String, Int>? {
        val dto = runCatching {
            json.decodeFromString(SearchCallDto.serializer(), text)
        }.getOrNull() ?: return null
        val query = dto.query?.trim()
        if (query.isNullOrEmpty()) return null
        return query to (dto.max_results ?: DEFAULT_MAX_RESULTS).coerceIn(MIN_CALL_RESULTS, MAX_CALL_RESULTS)
    }

    private fun parseNews(text: String): Pair<String, Int>? {
        val dto = runCatching {
            json.decodeFromString(NewsCallDto.serializer(), text)
        }.getOrNull() ?: return null
        // An empty topic is a valid call: "today's top stories across the
        // spectrum".
        val topic = dto.topic?.trim().orEmpty()
        return topic to (dto.limit ?: DEFAULT_LIMIT).coerceIn(MIN_CALL_RESULTS, MAX_CALL_RESULTS)
    }

    private companion object {
        const val CLOSE = "```"
        val OPENERS =
            openersPrefixes("```search") + openersPrefixes("```news")
        const val MAX_FENCE_CHARS = 64 * 1024
        const val DEFAULT_MAX_RESULTS = 5
        const val DEFAULT_LIMIT = 5
        const val MIN_CALL_RESULTS = 1
        const val MAX_CALL_RESULTS = 10

        private fun openersPrefixes(opener: String) = listOf("\n$opener", opener)
    }
}

@Serializable
internal data class SearchCallDto(val query: String? = null, val max_results: Int? = null)

@Serializable
internal data class NewsCallDto(val topic: String? = null, val limit: Int? = null)
