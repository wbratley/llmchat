package com.wbratley.llmchat.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Streaming state machine that splits model output into visible text and
 * web-tool calls.
 *
 * Protocol (only meaningful when web tools are enabled for the conversation):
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
 * As a safety net two more shapes are recognised. First, the model's
 * *native* tool-call format, wherever it appears:
 *
 * ```
 * <tool_call>
 * {"name": "news", "arguments": {"topic": "budget"}}
 * </tool_call>
 * ```
 *
 * and the degenerate variant this model actually produces
 * (`<tool_call>` / `news` / the arguments / `</news>`). Second, what
 * llama.cpp's server-side tool-call parser leaves behind when it intercepts
 * that native block without `tools` in the request: the inner JSON object
 * as bare text, `news`-less and tag-less, e.g. a whole reply of
 * `{"topic": "", "limit": 1}` — a JSON object on its own line with the
 * protocol's keys is treated as a call (held back while streaming, so the
 * user never sees it), anything else is text. Recognising these keeps the
 * raw markup out of the UI and the transcript; anything tool-like that does
 * not parse marks the stream [Outcome.Malformed] so the caller fails the
 * message instead of persisting it as a successful reply.
 *
 * Feed [accept] token-by-token (arbitrary chunking); a block may straddle
 * chunk boundaries. A block still open when the stream ends, or one whose
 * content is not a valid tool call, marks the stream [Outcome.Malformed].
 * Call [finish] once the stream ends normally so text held back as a
 * possible opener prefix (e.g. a closing ```` ``` ````) is released.
 */
class WebToolDetector {
    enum class Outcome { Complete, Malformed }

    sealed interface Output {
        /** Visible answer text, in stream order. */
        data class Text(val text: String) : Output

        /**
         * A complete, valid tool call (general search or news). For news,
         * [group] selects the outlet group and [hours] the look-back window
         * (null = the service default); both only apply to native calls.
         */
        data class ToolCall(
            val kind: ToolKind,
            val query: String,
            val maxResults: Int,
            val group: String = "spectrum",
            val hours: Int? = null
        ) : Output
    }

    private data class Opener(val text: String, val kind: ToolKind?) {
        /** Fenced openers must sit at a line start; the native tag can appear anywhere. */
        val fenced: Boolean get() = kind != null
    }

    private sealed interface CloseResult {
        /** The block is still open: wait for more input. */
        data object Open : CloseResult

        /** A held-back segment that turned out to be plain text after all. */
        data class Text(val text: String) : CloseResult

        /** The block closed but its content is not a valid tool call. */
        data object Invalid : CloseResult

        data class Call(val call: Output.ToolCall) : CloseResult
    }

    private val openers =
        listOf(
            Opener("```search", ToolKind.SEARCH),
            Opener("```news", ToolKind.NEWS),
            Opener(NATIVE_OPEN, null)
        )

    private var pending = ""
    private var inBlock = false
    private var blockKind: ToolKind? = null
    private var malformed = false

    // A tool call the server's parser unwrapped arrives as a bare JSON object
    // on its own line (see class doc): held back from the moment it opens.
    private var bareOpen = false
    private var bareScan = 0
    private var bareDepth = 0
    private var bareInString = false
    private var bareEscaped = false

    val outcome: Outcome get() = if (malformed || inBlock) Outcome.Malformed else Outcome.Complete

    /** Accepts the next model chunk; returns visible text and/or tool calls. */
    fun accept(chunk: String): List<Output> {
        if (chunk.isEmpty()) return emptyList()
        pending += chunk
        val outputs = mutableListOf<Output>()
        while (true) {
            if (bareOpen) {
                when (val closed = closeBare()) {
                    CloseResult.Open -> break
                    is CloseResult.Text -> outputs += Output.Text(closed.text)
                    is CloseResult.Call -> outputs += closed.call
                    CloseResult.Invalid -> malformed = true
                }
            } else if (inBlock) {
                if (pending.length > MAX_BLOCK_CHARS) {
                    // Block content grew past any sane JSON call: go malformed.
                    malformed = true
                    inBlock = false
                    pending = ""
                    break
                }
                when (val closed = if (blockKind == null) closeNative() else closeFenced()) {
                    CloseResult.Open -> break
                    is CloseResult.Text -> outputs += Output.Text(closed.text)
                    CloseResult.Invalid -> malformed = true
                    is CloseResult.Call -> outputs += closed.call
                }
            } else {
                val open = openerAt(pending)
                if (open != null) {
                    if (open.first > 0) outputs += Output.Text(pending.substring(0, open.first))
                    pending = pending.substring(open.first + open.second.text.length)
                    inBlock = true
                    blockKind = open.second.kind
                    continue
                }
                val safe = safePrefixLength(pending)
                val brace = bareStart(pending, safe)
                if (brace >= 0) {
                    // Hold the object back; emit what precedes it.
                    if (brace > 0) outputs += Output.Text(pending.substring(0, brace))
                    pending = pending.substring(brace)
                    bareOpen = true
                    bareScan = 0
                    bareDepth = 0
                    bareInString = false
                    bareEscaped = false
                    continue
                }
                if (safe > 0) {
                    outputs += Output.Text(pending.substring(0, safe))
                    pending = pending.substring(safe)
                }
                break
            }
        }
        return outputs
    }

    /**
     * Call once the stream has ended normally: releases text that was held
     * back because it could still have grown into an opener (a trailing
     * backtick run such as a closing ```` ``` ````). Inside an open block
     * nothing is released — that stream is already [Outcome.Malformed].
     */
    fun finish(): List<Output> {
        val held = pending
        pending = ""
        bareOpen = false
        if (inBlock) {
            // A native block still open here usually means the server's
            // tool-call parser swallowed the closing tag: if the body parses,
            // it is a call after all. A fenced block left open is a genuine
            // cut-off and stays Malformed.
            val call = if (blockKind == null) parseNative(held) else null
            if (call == null) return emptyList()
            inBlock = false
            return listOf(call)
        }
        return if (held.isEmpty()) emptyList() else listOf(Output.Text(held))
    }

    /** Consumes a fenced block from [pending] once its closing ``` has arrived. */
    private fun closeFenced(): CloseResult {
        val close = pending.indexOf(CLOSE)
        if (close < 0) return CloseResult.Open
        val block = pending.substring(0, close)
        pending = pending.substring(close + CLOSE.length)
        inBlock = false
        return parseFenced(blockKind!!, block)?.let { CloseResult.Call(it) } ?: CloseResult.Invalid
    }

    /**
     * Consumes a native tool-call block from [pending] once its closing tag
     * (`</tool_call>` or `</name>`, on its own line or not) has arrived.
     */
    private fun closeNative(): CloseResult {
        val close = pending.indexOf("</")
        if (close < 0) return CloseResult.Open
        val end = pending.indexOf('>', close + 2)
        if (end < 0) return CloseResult.Open
        val block = pending.substring(0, close)
        pending = pending.substring(end + 1)
        inBlock = false
        return parseNative(block)?.let { CloseResult.Call(it) } ?: CloseResult.Invalid
    }

    /**
     * Scans the held-back bare object for its closing brace (string-aware).
     * Returns the parsed call, the text if it is not a tool call, or Open to
     * keep waiting. Over [MAX_BARE_CHARS] it is released as text.
     */
    private fun closeBare(): CloseResult {
        var i = bareScan
        while (i < pending.length) {
            val c = pending[i]
            if (bareInString) {
                when {
                    bareEscaped -> bareEscaped = false
                    c == '\\' -> bareEscaped = true
                    c == '"' -> bareInString = false
                }
            } else {
                when (c) {
                    '"' -> bareInString = true

                    '{' -> bareDepth++

                    '}' -> {
                        bareDepth--
                        if (bareDepth == 0) {
                            val obj = pending.substring(0, i + 1)
                            pending = pending.substring(i + 1)
                            bareOpen = false
                            return parseBare(obj)?.let { CloseResult.Call(it) } ?: CloseResult.Text(obj)
                        }
                    }
                }
            }
            i++
        }
        bareScan = i
        if (pending.length > MAX_BARE_CHARS) {
            val text = pending
            pending = ""
            bareOpen = false
            return CloseResult.Text(text)
        }
        return CloseResult.Open
    }

    /** Index of a `{` at the start of [text] or right after a newline, before [limit]. */
    private fun bareStart(text: String, limit: Int): Int {
        if (limit <= 0) return -1
        if (text[0] == '{') return 0
        val i = text.indexOf("\n{")
        return if (i >= 0 && i + 1 < limit) i + 1 else -1
    }

    /**
     * A bare JSON object is a tool call when its keys are exactly the
     * protocol's (`query`/`max_results` or `topic`/`limit`) or it is the
     * canonical `{name, arguments}` form. Anything else is just text.
     */
    private fun parseBare(text: String): Output.ToolCall? {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (name != null) return nativeCall(name, obj["arguments"] as? JsonObject ?: obj)
        val keys = obj.keys
        return when {
            "query" in keys && keys.all { it == "query" || it == "max_results" } -> nativeCall("search", obj)
            "topic" in keys && keys.all { it == "topic" || it == "limit" } -> nativeCall("news", obj)
            else -> null
        }
    }

    /**
     * The earliest valid opener in [text], as (index, opener). Fenced openers
     * must sit at the start of the text or right after a newline, followed by
     * a line break or whitespace (the JSON comes on the next line). The
     * native tag is accepted anywhere: missing it leaks raw markup into a
     * persisted reply, which is worse than a false positive (the message
     * just fails and can be retried).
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
                val valid = if (opener.fenced) {
                    atLineStart && (after == '\n' || after == '\r' || after == ' ' || after == '\t')
                } else {
                    true
                }
                if (valid) {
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
     * remainder is a suffix that could still grow into an opener.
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

    private fun parseFenced(kind: ToolKind, block: String): Output.ToolCall? {
        val trimmed = block.trim()
        if (trimmed.isEmpty()) return null
        return when (kind) {
            ToolKind.SEARCH -> {
                val dto = runCatching { json.decodeFromString(SearchCallDto.serializer(), trimmed) }.getOrNull()
                    ?: return null
                val query = dto.query?.trim()
                if (query.isNullOrEmpty()) return null
                Output.ToolCall(kind, query, clamp(dto.max_results ?: DEFAULT_MAX_RESULTS))
            }

            ToolKind.NEWS -> {
                val dto = runCatching { json.decodeFromString(NewsCallDto.serializer(), trimmed) }.getOrNull()
                    ?: return null
                // An empty topic is a valid call: "today's top stories across
                // the spectrum".
                Output.ToolCall(kind, dto.topic?.trim().orEmpty(), clamp(dto.limit ?: DEFAULT_LIMIT))
            }
        }
    }

    /**
     * Parses the body of a native tool-call block: the canonical
     * `{"name": …, "arguments": {…}}` form, or the observed
     * `<name>`-on-a-line / arguments-on-the-next-lines form.
     */
    private fun parseNative(block: String): Output.ToolCall? {
        val text = block.trim()
        if (text.isEmpty()) return null
        val canonical = runCatching { json.decodeFromString(NativeCallDto.serializer(), text) }.getOrNull()
        if (canonical != null && !canonical.name.isNullOrBlank()) {
            return nativeCall(canonical.name.trim(), canonical.arguments ?: JsonObject(emptyMap()))
        }
        val newline = text.indexOf('\n')
        if (newline < 0) return null
        val name = text.substring(0, newline).trim().trim('"')
        val args = runCatching { json.parseToJsonElement(text.substring(newline + 1).trim()) }
            .getOrNull() as? JsonObject ?: return null
        return nativeCall(name, args)
    }

    companion object {
        const val CLOSE = "```"

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Parses a native (OpenAI `tool_calls`) function call for this app's
         * tools: [name] is `search` or `news`, [argumentsJson] its arguments
         * object. Null when the tool or the arguments are not valid.
         */
        fun nativeCall(name: String, argumentsJson: String): Output.ToolCall? {
            val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull() ?: return null
            return nativeCall(name, args)
        }

        private fun nativeCall(name: String, args: JsonObject): Output.ToolCall? = when (name.lowercase()) {
            "search" -> {
                val query = args.string("query")
                if (query.isNullOrEmpty()) {
                    null
                } else {
                    Output.ToolCall(ToolKind.SEARCH, query, clamp(args.int("max_results") ?: DEFAULT_MAX_RESULTS))
                }
            }

            "news" -> Output.ToolCall(
                ToolKind.NEWS,
                args.string("topic").orEmpty(),
                clamp(args.int("limit") ?: DEFAULT_LIMIT),
                group = args.string("group")?.takeIf { GROUP.matches(it) } ?: "spectrum",
                hours = args.int("hours")?.coerceIn(1, MAX_HOURS)
            )

            else -> null
        }

        private fun JsonObject.string(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

        private fun clamp(n: Int): Int = n.coerceIn(MIN_CALL_RESULTS, MAX_CALL_RESULTS)

        /**
         * The model's native (Qwen/Hermes-style) tool-call tags. Built by
         * concatenation on purpose: the literal tag is a single token for
         * this model and the llama.cpp server cuts generation on it, which
         * once stripped the name out of this very file (issue #1). Keep it
         * split; the same constants are used wherever the tag must appear in
         * a prompt.
         */
        const val NATIVE_OPEN = "<" + "tool_call>"
        const val NATIVE_CLOSE = "</" + "tool_call>"

        private val OPENERS = openersPrefixes("```search") + openersPrefixes("```news") + listOf(NATIVE_OPEN)
        private const val MAX_BLOCK_CHARS = 64 * 1024
        private const val MAX_BARE_CHARS = 2048
        private const val DEFAULT_MAX_RESULTS = 5
        private const val DEFAULT_LIMIT = 5
        private const val MIN_CALL_RESULTS = 1
        private const val MAX_CALL_RESULTS = 10
        private const val MAX_HOURS = 336
        private val GROUP = Regex("[a-z]{2,24}")

        private fun openersPrefixes(opener: String) = listOf("\n$opener", opener)
    }
}

@Serializable
internal data class SearchCallDto(val query: String? = null, val max_results: Int? = null)

@Serializable
internal data class NewsCallDto(val topic: String? = null, val limit: Int? = null)

@Serializable
internal data class NativeCallDto(val name: String? = null, val arguments: JsonObject? = null)
