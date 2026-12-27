package com.wbratley.llmchat.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Streaming state machine that splits model output into visible text and
 * search calls.
 *
 * Protocol (only active when web search is enabled for the conversation):
 * when the model wants to search it emits exactly one fenced block
 *
 * ```
 * ```search
 * {"query": "…", "max_results": 5}
 * ```
 * ```
 *
 * and stops. The block content is withheld (never shown in the UI), parsed
 * as JSON, and emitted as [Output.SearchCall]; everything outside the fence
 * is emitted as [Output.Text] in stream order.
 *
 * Feed [accept] token-by-token (arbitrary chunking); a fence may straddle
 * chunk boundaries. A fence still open when the stream ends, a fence whose
 * content is not a valid search call, or a fence larger than
 * [MAX_FENCE_CHARS] marks the stream [Outcome.Malformed] (the caller fails
 * the message).
 */
class SearchBlockDetector {
    enum class Outcome { Complete, Malformed }

    sealed interface Output {
        /** Visible answer text, in stream order. */
        data class Text(val text: String) : Output

        /** A complete, valid search call. */
        data class SearchCall(val query: String, val maxResults: Int) : Output
    }

    private val json = Json { ignoreUnknownKeys = true }
    private var pending = ""
    private var inFence = false
    private var malformed = false

    val outcome: Outcome get() = if (malformed || inFence) Outcome.Malformed else Outcome.Complete

    /** Accepts the next model chunk; returns visible text and/or search calls. */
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
                val block = pending.substring(0, close)
                pending = pending.substring(close + CLOSE.length)
                inFence = false
                val call = parseBlock(block)
                if (call == null) {
                    malformed = true
                } else {
                    outputs += Output.SearchCall(call.first, call.second)
                }
            } else {
                val open = openerIndex(pending)
                if (open < 0) {
                    val safe = safePrefixLength(pending)
                    if (safe > 0) {
                        outputs += Output.Text(pending.substring(0, safe))
                        pending = pending.substring(safe)
                    }
                    break
                }
                if (open > 0) outputs += Output.Text(pending.substring(0, open))
                pending = pending.substring(open + OPENER.length)
                inFence = true
            }
        }
        return outputs
    }

    private fun parseBlock(block: String): Pair<String, Int>? {
        val trimmed = block.trim()
        if (trimmed.isEmpty()) return null
        val dto = runCatching {
            json.decodeFromString(SearchCallDto.serializer(), trimmed)
        }.getOrNull() ?: return null
        val query = dto.query?.trim()
        if (query.isNullOrEmpty()) return null
        val max = (dto.max_results ?: DEFAULT_MAX_RESULTS).coerceIn(MIN_MAX_RESULTS, MAX_CALL_RESULTS)
        return query to max
    }

    /** Index of a valid fence opener, or -1. */
    private fun openerIndex(text: String): Int {
        var from = 0
        while (true) {
            val idx = text.indexOf(OPENER, from)
            if (idx < 0) return -1
            val atLineStart = idx == 0 || text[idx - 1] == '\n'
            val after = text.getOrNull(idx + OPENER.length) ?: '\n'
            if (atLineStart && (after == '\n' || after == '\r' || after == ' ' || after == '\t')) {
                return idx
            }
            from = idx + 1
        }
    }

    /**
     * Length of the longest prefix of [text] that is safe to emit: the
     * remainder is a suffix that could still grow into a fence opener.
     */
    private fun safePrefixLength(text: String): Int {
        val maxLen = minOf(text.length, OPENERS.maxOf { it.length })
        for (len in maxLen downTo 1) {
            val suffix = text.substring(text.length - len)
            if (OPENERS.any { it.startsWith(suffix) }) {
                return text.length - len
            }
        }
        return text.length
    }

    private companion object {
        const val OPENER = "```search"
        const val CLOSE = "```"
        val OPENERS = listOf("\n```search", "```search")
        const val MAX_FENCE_CHARS = 64 * 1024
        const val DEFAULT_MAX_RESULTS = 5
        const val MIN_MAX_RESULTS = 1
        const val MAX_CALL_RESULTS = 10
    }
}

@Serializable
internal data class SearchCallDto(val query: String? = null, val max_results: Int? = null)
