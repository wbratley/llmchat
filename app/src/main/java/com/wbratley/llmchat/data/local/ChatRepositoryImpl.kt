package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRepository
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.NewsCluster
import com.wbratley.llmchat.domain.NewsFetcher
import com.wbratley.llmchat.domain.NewsGroup
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.SearchPolicy
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.ToolCallRecord
import com.wbratley.llmchat.domain.ToolDefinition
import com.wbratley.llmchat.domain.ToolKind
import com.wbratley.llmchat.domain.WallClock
import com.wbratley.llmchat.domain.WebSearcher
import com.wbratley.llmchat.domain.WebToolDetector
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Room-backed chat repository.
 *
 * [send] persists the user message immediately, then streams the reply; the
 * assistant message is persisted once, on Done / Error / cancellation (a
 * cancelled stream keeps its partial answer).
 *
 * Web tools (when enabled for the turn via [search]): the model emits a
 * fenced ```search block (general web search via [webSearcher], SearXNG
 * only) or ```news block (spectrum news via [newsFetcher]); each runs
 * against the configured LAN endpoint only — never arbitrary hosts — is
 * logged in `search_events`, and the model is re-invoked with the
 * results. Bounded by [MAX_TOOLS_PER_TURN].
 */
@Singleton
class ChatRepositoryImpl
@Inject
constructor(
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao,
    private val searchEventDao: SearchEventDao,
    private val chatApi: ChatApi,
    private val webSearcher: WebSearcher,
    private val newsFetcher: NewsFetcher,
    private val clock: WallClock,
    /**
     * Runs the final persistence. Must survive cancellation of the collecting
     * coroutine (Stop / app death), so it is a scope independent of the caller.
     * Injected for tests; production uses [Dispatchers.IO].
     */
    private val writeDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ChatRepository {

    private val writeScope = CoroutineScope(SupervisorJob() + writeDispatcher)

    override fun sessions(): Flow<List<ChatSession>> =
        sessionDao.observeAll().map { list -> list.map { it.fromEntity() } }

    override fun messages(sessionId: Long): Flow<List<ChatMessage>> = combine(
        messageDao.observeAll(sessionId),
        searchEventDao.observeBySession(sessionId)
    ) { messages, events ->
        val byMessage = events.groupBy { it.messageId }
        messages.map {
            it.fromEntity(byMessage[it.id].orEmpty().map { e -> e.fromEntity() })
        }
    }

    override suspend fun createSession(): Long = sessionDao.insert(
        SessionEntity(
            id = 0,
            title = null,
            createdAt = clock.nowMs(),
            lastMessageAt = clock.nowMs(),
            searchEnabled = false
        )
    )

    override suspend fun deleteSession(sessionId: Long) {
        // Children before parents: search_events references the session and
        // its messages (FK CASCADE covers the rest, this is explicit so the
        // order is visible where it must hold).
        searchEventDao.deleteBySession(sessionId)
        messageDao.deleteBySession(sessionId)
        sessionDao.delete(sessionId)
    }

    override suspend fun setSearchEnabled(sessionId: Long, enabled: Boolean) {
        sessionDao.setSearchEnabled(sessionId, enabled)
    }

    override fun send(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        parts: List<ContentPart>
    ): Flow<ChatEvent> = streamReply(sessionId, settings, search, userParts = parts, failedMessageId = null)

    override fun retry(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        failedMessageId: Long
    ): Flow<ChatEvent> = streamReply(sessionId, settings, search, userParts = null, failedMessageId = failedMessageId)

    /**
     * Servers that rejected native `tools` during this process: they get the
     * text protocol for the rest of the run (keyed by URL and model).
     */
    private val nativeToolsUnsupported = mutableSetOf<String>()

    private fun streamReply(
        sessionId: Long,
        server: ServerSettings,
        search: SearchSettings?,
        userParts: List<ContentPart>?,
        failedMessageId: Long?
    ): Flow<ChatEvent> = callbackFlow {
        val now = clock.nowMs()
        if (userParts != null) {
            val userMessage = ChatMessage(
                id = 0,
                sessionId = sessionId,
                role = MessageRole.USER,
                parts = userParts,
                reasoning = null,
                createdAt = now
            )
            messageDao.insert(userMessage.toEntity())
            sessionDao.touch(sessionId, now)
            autoTitleSession(sessionId, userParts)
        } else {
            // Retry: drop the failed placeholder (and its logged tool calls)
            // before streaming the new reply.
            val failedId = failedMessageId ?: 0L
            searchEventDao.deleteByMessage(failedId)
            messageDao.deleteById(failedId)
        }

        // Only completed turns go back to the model: a failed reply is not a
        // turn the model ever finished, and feeding it back teaches it the
        // very output that failed (e.g. a malformed tool call).
        val history = messageDao.history(sessionId)
            .filter { it.status == MessageStatus.OK.name }
            .map { it.fromEntity() }

        // Web tools are offered only when the user enabled them for this
        // conversation. Preferred form: native function calling (the server
        // parses the model's call). Fallback: the text protocol (fenced
        // blocks in the content), used when disabled, known-unsupported for
        // this server, or rejected mid-turn below.
        val toolsOn = search?.enabled == true
        var native =
            toolsOn && server.nativeToolCalls && "${server.serverUrl}|${server.model}" !in nativeToolsUnsupported
        fun systemMessages() = if (!toolsOn) {
            emptyList()
        } else {
            listOf(
                ChatMessage(
                    id = 0,
                    sessionId = sessionId,
                    role = MessageRole.SYSTEM,
                    parts = listOf(ContentPart.Text(webPrompt(search, native))),
                    reasoning = null,
                    createdAt = clock.nowMs()
                )
            )
        }

        val answer = StringBuilder()
        val thinking = StringBuilder()
        val searchEvents = mutableListOf<SearchEvent>()
        var failed = false
        var errorMessage: String? = null
        var cancelled = false
        // The sub-stream's Done is held back until the whole reply (possibly
        // several tool-loop iterations) is finished, then forwarded once.
        var gotDone = false
        // Transcript for follow-up model invocations (the tool loop).
        var transcript: List<ChatMessage> = systemMessages() + history

        /** Fails the reply with [message]; the reason is persisted on it. */
        suspend fun fail(message: String) {
            failed = true
            errorMessage = message
            send(ChatEvent.Error(message))
        }

        try {
            outer@ while (true) {
                val detector = WebToolDetector()
                // Text appended during this iteration only (for the transcript).
                val iterationStart = answer.length
                var streamError: String? = null
                var call: WebToolDetector.Output.ToolCall? = null
                val nativeCalls = mutableListOf<ChatEvent.ToolCall>()
                gotDone = false

                val request = ChatRequest(
                    model = server.model,
                    messages = transcript,
                    tools = if (native && search != null) toolDefinitions(search, newsGroups(search)) else emptyList()
                )
                try {
                    chatApi.stream(server, request).collect { event ->
                        when (event) {
                            is ChatEvent.Token -> detector.accept(event.text).forEach { out ->
                                when (out) {
                                    is WebToolDetector.Output.Text -> {
                                        answer.append(out.text)
                                        send(ChatEvent.Token(out.text))
                                    }

                                    is WebToolDetector.Output.ToolCall -> {
                                        call = out
                                        send(ChatEvent.SearchStarted(out.query, out.kind))
                                    }
                                }
                            }

                            is ChatEvent.Thinking -> {
                                thinking.append(event.text)
                                send(event)
                            }

                            is ChatEvent.ToolCall -> nativeCalls += event

                            is ChatEvent.SearchStarted -> Unit

                            is ChatEvent.Error -> streamError = event.message

                            is ChatEvent.Done -> gotDone = true
                        }
                    }
                } catch (e: CancellationException) {
                    // User pressed Stop (or the app went to background):
                    // keep the partial answer.
                    cancelled = true
                }

                if (cancelled) break@outer
                // Release text held back as a possible opener prefix (e.g. a
                // closing ```): the stream is over, it cannot become one.
                for (out in detector.finish()) {
                    when (out) {
                        is WebToolDetector.Output.Text -> {
                            answer.append(out.text)
                            send(ChatEvent.Token(out.text))
                        }

                        is WebToolDetector.Output.ToolCall -> call = out
                    }
                }

                // A server without tool support rejects `tools` outright:
                // switch this server to the text protocol and redo the turn.
                val error = streamError
                if (error != null && native && request.tools.isNotEmpty() && error.isToolRejection()) {
                    nativeToolsUnsupported += "${server.serverUrl}|${server.model}"
                    native = false
                    answer.setLength(iterationStart)
                    transcript = systemMessages() + history
                    continue@outer
                }

                if (detector.outcome == WebToolDetector.Outcome.Malformed) {
                    fail("Malformed web tool call from the model")
                    break@outer
                }
                if (error != null) {
                    fail(error)
                    break@outer
                }

                if (nativeCalls.isNotEmpty()) {
                    // Native calls win over any fenced block the model may
                    // also have written.
                    val settings = search
                    if (settings == null) {
                        fail("Web tools are not available")
                        break@outer
                    }
                    val results = mutableListOf<ChatMessage>()
                    var ranOut = false
                    for (toolCall in nativeCalls) {
                        // Parallel calls are normal under native calling: run
                        // as many as the per-turn cap allows and tell the model
                        // the rest were skipped, instead of failing the turn.
                        if (searchEvents.size >= MAX_TOOLS_PER_TURN) {
                            results += toolResult(toolCall.id, skippedToolResult(MAX_TOOLS_PER_TURN))
                            continue
                        }
                        val parsed = WebToolDetector.nativeCall(toolCall.name, toolCall.argumentsJson)
                        if (parsed == null || !toolAvailable(settings, parsed.kind)) {
                            fail("The model asked for an unavailable tool (${toolCall.name})")
                            ranOut = true
                            break
                        }
                        send(ChatEvent.SearchStarted(parsed.query, parsed.kind))
                        var text: String? = null
                        try {
                            text = when (parsed.kind) {
                                ToolKind.SEARCH -> {
                                    val results = SearchPolicy(
                                        settings.allowedDomains.toSet(),
                                        settings.blockedDomains.toSet()
                                    )
                                        .filter(
                                            webSearcher.search(
                                                settings.endpoint,
                                                parsed.query,
                                                minOf(parsed.maxResults, settings.maxResults)
                                            )
                                        )
                                    searchEvents += SearchEvent(parsed.query, MessageStatus.OK, results)
                                    resultsMessage(parsed.query, results, remind = false)
                                }

                                ToolKind.NEWS -> {
                                    val clusters = newsFetcher.news(
                                        settings.newsEndpoint,
                                        parsed.query,
                                        minOf(parsed.maxResults, settings.maxResults),
                                        group = parsed.group,
                                        hours = parsed.hours
                                    )
                                    searchEvents +=
                                        SearchEvent(
                                            parsed.query,
                                            MessageStatus.OK,
                                            newsResults(clusters),
                                            ToolKind.NEWS
                                        )
                                    newsMessage(parsed.query, clusters, remind = false, group = parsed.group)
                                }
                            }
                        } catch (e: CancellationException) {
                            cancelled = true
                            break
                        } catch (e: Exception) {
                            searchEvents += SearchEvent(parsed.query, MessageStatus.FAILED, emptyList(), parsed.kind)
                            fail(toolFailureMessage(parsed.kind, e))
                            ranOut = true
                            break
                        }
                        results += toolResult(toolCall.id, text)
                    }
                    if (cancelled || ranOut) break@outer
                    val iterationAnswer = answer.substring(iterationStart)
                    transcript = transcript +
                        ChatMessage(
                            id = 0,
                            sessionId = sessionId,
                            role = MessageRole.ASSISTANT,
                            parts = if (iterationAnswer.isEmpty()) {
                                emptyList()
                            } else {
                                listOf(
                                    ContentPart.Text(iterationAnswer)
                                )
                            },
                            reasoning = null,
                            createdAt = clock.nowMs(),
                            toolCalls = nativeCalls.map { ToolCallRecord(it.id, it.name, it.argumentsJson) }
                        ) +
                        results
                    continue@outer
                }

                val toolCall = call ?: break@outer

                val searchSettings = search
                if (searchSettings == null || !toolAvailable(searchSettings, toolCall.kind)) {
                    fail(
                        if (toolCall.kind == ToolKind.NEWS) {
                            "News feeds are not available"
                        } else {
                            "Web search is not available"
                        }
                    )
                    break@outer
                }
                if (searchEvents.size >= MAX_TOOLS_PER_TURN) {
                    fail("Web tool limit reached for this reply")
                    break@outer
                }

                val policy = SearchPolicy(
                    searchSettings.allowedDomains.toSet(),
                    searchSettings.blockedDomains.toSet()
                )
                var toolFailed = false
                var followUp: String? = null
                try {
                    when (toolCall.kind) {
                        ToolKind.SEARCH -> {
                            val results = policy.filter(
                                webSearcher.search(
                                    searchSettings.endpoint,
                                    toolCall.query,
                                    minOf(toolCall.maxResults, searchSettings.maxResults)
                                )
                            )
                            searchEvents += SearchEvent(toolCall.query, MessageStatus.OK, results)
                            followUp = resultsMessage(toolCall.query, results, remind = true)
                        }

                        ToolKind.NEWS -> {
                            val clusters = newsFetcher.news(
                                searchSettings.newsEndpoint,
                                toolCall.query,
                                minOf(toolCall.maxResults, searchSettings.maxResults),
                                group = toolCall.group,
                                hours = toolCall.hours
                            )
                            searchEvents += SearchEvent(
                                toolCall.query,
                                MessageStatus.OK,
                                newsResults(clusters),
                                ToolKind.NEWS
                            )
                            followUp = newsMessage(toolCall.query, clusters, remind = true, group = toolCall.group)
                        }
                    }
                } catch (e: CancellationException) {
                    cancelled = true
                } catch (e: Exception) {
                    toolFailed = true
                    searchEvents += SearchEvent(
                        toolCall.query,
                        MessageStatus.FAILED,
                        emptyList(),
                        toolCall.kind
                    )
                    fail(toolFailureMessage(toolCall.kind, e))
                }
                if (cancelled || toolFailed) break@outer
                val followUpText = followUp!!

                // Re-invoke the model: its answer so far *in this iteration*,
                // then the results as a user-role message (works with any
                // server). Earlier iterations are already on the transcript.
                val iterationAnswer = answer.substring(iterationStart)
                transcript = transcript +
                    ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        parts = if (iterationAnswer.isEmpty()) {
                            emptyList()
                        } else {
                            listOf(ContentPart.Text(iterationAnswer))
                        },
                        reasoning = null,
                        createdAt = clock.nowMs()
                    ) +
                    ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.USER,
                        parts = listOf(ContentPart.Text(followUpText)),
                        reasoning = null,
                        createdAt = clock.nowMs()
                    )
            }
            // Error is terminal: a stream that ended cleanly but whose reply
            // then failed (malformed tool call, failed search) must not also
            // report Done.
            if (gotDone && !failed) {
                send(ChatEvent.Done)
            }
        } finally {
            // The collector may already be gone (Stop): persist the result on a
            // scope that survives collector cancellation.
            val hadContent = answer.isNotEmpty() || thinking.isNotEmpty() || searchEvents.isNotEmpty()
            writeScope.launch {
                if (failed || hadContent) {
                    val message = ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        parts = if (answer.isNotEmpty()) {
                            listOf(ContentPart.Text(answer.toString()))
                        } else {
                            emptyList()
                        },
                        reasoning = thinking.toString().takeIf { it.isNotEmpty() },
                        createdAt = clock.nowMs(),
                        status = if (failed) MessageStatus.FAILED else MessageStatus.OK,
                        error = errorMessage
                    )
                    val messageId = messageDao.insert(message.toEntity())
                    for (event in searchEvents) {
                        searchEventDao.insert(event.toEntity(sessionId, messageId, clock.nowMs()))
                    }
                    sessionDao.touch(sessionId, clock.nowMs())
                }
            }
            // Close the channel once the block is about to return: callbackFlow
            // throws IllegalStateException if the block returns while the channel
            // is still open (no awaitClose is used, so this is mandatory).
            close()
        }
    }

    private fun toolResult(id: String, text: String): ChatMessage = ChatMessage(
        id = 0,
        sessionId = 0,
        role = MessageRole.TOOL,
        parts = listOf(ContentPart.Text(text)),
        reasoning = null,
        createdAt = 0,
        toolCallId = id
    )

    private fun skippedToolResult(cap: Int): String =
        "Not executed: the per-turn limit of $cap tool calls was reached. " +
            "Answer with the results you already have; do not call more tools for this."

    /**
     * Outlet groups the news service can serve, cached for the process
     * (newsbox's own list, so a new group needs no app update). Falls back to
     * the spectrum group when the service cannot list them.
     */
    private val newsGroupsCache = mutableMapOf<String, Pair<Long, List<NewsGroup>>>()

    private suspend fun newsGroups(settings: SearchSettings): List<NewsGroup> {
        val key = settings.newsEndpoint
        val cached = newsGroupsCache[key]
        if (cached != null && clock.nowMs() - cached.first < NEWS_GROUPS_TTL_MS) return cached.second
        val groups = runCatching { newsFetcher.groups(settings.newsEndpoint) }
            .getOrNull()
            .orEmpty()
            .ifEmpty { listOf(NewsGroup.SPECTRUM) }
        newsGroupsCache[key] = clock.nowMs() to groups
        return groups
    }

    private fun toolFailureMessage(kind: ToolKind, e: Exception): String = if (kind == ToolKind.NEWS) {
        "News feed fetch failed: ${e.message}"
    } else {
        "Web search failed: ${e.message}"
    }

    /** Whether a stream error is the server refusing the `tools` field. */
    private fun String.isToolRejection(): Boolean =
        startsWith("HTTP 4") && (contains("tool", ignoreCase = true) || contains("function", ignoreCase = true))

    private fun toolAvailable(settings: SearchSettings, kind: ToolKind): Boolean = when (kind) {
        ToolKind.SEARCH -> settings.searchAvailable
        ToolKind.NEWS -> settings.newsAvailable
    }

    /** Flattens news clusters into the log's [SearchResult] shape (one per article). */
    private fun newsResults(clusters: List<NewsCluster>): List<SearchResult> = clusters.flatMap { cluster ->
        cluster.articles.map { a ->
            SearchResult(
                title = a.title,
                url = a.url,
                snippet = a.summary?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    "${a.outlet} [${a.lean}] — ${it.take(MAX_NEWS_SNIPPET_CHARS)}"
                } ?: "${a.outlet} [${a.lean}]"
            )
        }
    }

    private fun newsMessage(
        topic: String,
        clusters: List<NewsCluster>,
        remind: Boolean,
        group: String = NewsGroup.SPECTRUM.id
    ): String {
        val feeds = if (group == NewsGroup.SPECTRUM.id) "the spectrum news feeds" else "the $group news feeds"
        val order = if (group == NewsGroup.SPECTRUM.id) " (outlets ordered left to right)" else ""
        val header = if (topic.isBlank()) {
            "Top stories from $feeds right now:"
        } else {
            "News clusters for \"$topic\" from $feeds$order:"
        }
        if (clusters.isEmpty()) {
            return "$header\nNo matching coverage found. Answer the user's original request " +
                "from your own knowledge, and say the feeds had no matching coverage."
        }
        val sb = StringBuilder(header).append('\n')
        clusters.forEachIndexed { i, cluster ->
            sb.append("Story ").append(i + 1).append(":\n")
            cluster.articles.forEach { a ->
                sb.append("- ").append(a.outlet).append(" [").append(a.lean).append("]: ")
                    .append(a.title).append(" — ").append(a.url)
                val summary = a.summary?.trim().orEmpty()
                if (summary.isNotEmpty()) {
                    sb.append('\n').append("  ").append(summary.take(MAX_SNIPPET_CHARS))
                }
                sb.append('\n')
            }
        }
        sb.append(
            "Note where outlets across the spectrum agree or diverge in framing; " +
                "cite outlets and URLs where useful."
        )
        if (remind) sb.append(toolReminder(ToolKind.NEWS))
        return sb.toString()
    }

    /**
     * Concrete protocol reinforcement appended to tool-result messages. This
     * model otherwise emits native function-calling tags (the XML tool-call tag
     * and its close) instead of the fenced block the detector expects; showing
     * the exact bytes it must produce, and the exact bytes to avoid, keeps it
     * on protocol.
     */
    private fun toolReminder(kind: ToolKind): String {
        val example = if (kind == ToolKind.NEWS) {
            "```news\n{\"topic\": \"budget\", \"limit\": 5}\n```"
        } else {
            "```search\n{\"query\": \"budget 2026\", \"max_results\": 5}\n```"
        }
        return "\n\nReminder: a tool block is exactly three lines: a line with ```" + kind.name.lowercase() +
            ", then the JSON object, then a line with exactly ```. Do not use the model's native " +
            "function-calling tags (" + WebToolDetector.NATIVE_OPEN + " … " + WebToolDetector.NATIVE_CLOSE +
            ") or any other XML-style markup. For example, a valid " + kind.name.lowercase() + " block is " +
            "exactly: $example"
    }

    private fun resultsMessage(query: String, results: List<SearchResult>, remind: Boolean): String {
        if (results.isEmpty()) {
            return "Web search for \"$query\" returned no results. " +
                "Answer the user's original request from your own knowledge, " +
                "or ask for clarification." + (if (remind) toolReminder(ToolKind.SEARCH) else "")
        }
        val sb = StringBuilder("Web search results for \"").append(query).append("\":\n")
        results.forEachIndexed { i, r ->
            sb.append(i + 1).append(". ").append(r.title).append(" — ").append(r.url)
            val snippet = r.snippet?.trim().orEmpty()
            if (snippet.isNotEmpty()) {
                sb.append('\n').append(snippet.take(MAX_SNIPPET_CHARS))
            }
            sb.append('\n')
        }
        sb.append("Answer the user's original request using these results; cite URLs where useful.")
        if (remind) sb.append(toolReminder(ToolKind.SEARCH))
        return sb.toString()
    }

    private suspend fun autoTitleSession(sessionId: Long, parts: List<ContentPart>) {
        val raw = parts.filterIsInstance<ContentPart.Text>().firstOrNull()?.text.orEmpty()
        val title = raw.replace('\n', ' ').trim().take(TITLE_LENGTH).trimEnd()
        if (title.isNotEmpty()) {
            sessionDao.setTitleIfBlank(sessionId, title)
        }
    }

    companion object {
        /**
         * The system prompt introducing the web tools, restricted to the tools
         * that are actually configured (an unconfigured tool must never be
         * promised to the model). With [native] the server handles calling
         * (OpenAI function calling) and only the usage rules are stated;
         * without it, the fenced text protocol is spelled out.
         */
        internal fun webPrompt(settings: SearchSettings, native: Boolean = true): String {
            val tools = mutableListOf<String>()
            if (settings.newsAvailable) {
                tools +=
                    "news — live news feeds in outlet groups (spectrum: 10 UK outlets, left to right; " +
                    "tech, world and others as listed on the tool); same-event articles are grouped into " +
                    "story clusters. \"topic\" may be empty (\"\") for today's top stories; \"limit\" is the " +
                    "number of story clusters (1-10, default 5); \"hours\" widens the look-back window up to 14 days."
            }
            if (settings.searchAvailable) {
                tools +=
                    "search — general web search, for facts, verification, and anything not in the news. " +
                    "\"max_results\" is optional (1-10, default 5)."
            }
            val how = if (native) {
                "Call a tool by name; the results come back to you before you answer."
            } else {
                "Emit at most one tool block per response, placed at the end of your message, " +
                    "containing only the JSON object:\n" +
                    (if (settings.newsAvailable) "```news\n{\"topic\": \"budget\", \"limit\": 5}\n```\n" else "") +
                    (
                        if (settings.searchAvailable) {
                            "```search\n{\"query\": \"budget 2026\", " +
                                "\"max_results\": 5}\n```"
                        } else {
                            ""
                        }
                        )
            }
            return "Web access is enabled for this conversation. You have these tools:\n" +
                tools.joinToString(prefix = "- ", separator = "\n- ") + "\n\n" +
                "Rules:\n" +
                "- $how\n" +
                "- After the results arrive, answer the user's original request, " +
                "citing outlets and URLs where useful.\n" +
                "- Use news when the user asks about current events, headlines, coverage, or how " +
                "different papers frame a story; use search for facts and other web lookups.\n" +
                "- If you do not need the web, answer normally."
        }

        /** The OpenAI function definitions for the configured tools (native calling). */
        internal fun toolDefinitions(
            settings: SearchSettings,
            groups: List<NewsGroup> = listOf(NewsGroup.SPECTRUM)
        ): List<ToolDefinition> = buildList {
            if (settings.newsAvailable) {
                val groupList = groups.ifEmpty { listOf(NewsGroup.SPECTRUM) }
                val groupEnum = groupList.joinToString(", ") { "\"${it.id}\"" }
                val groupHelp = groupList.joinToString("; ") { "${it.id} = ${it.description}" }
                add(
                    ToolDefinition(
                        name = "news",
                        description = "Live news headlines from outlet groups, grouped into story clusters. " +
                            "Pick the group that fits the subject: $groupHelp. Use for current events, " +
                            "headlines, and how different outlets frame a story.",
                        parametersJson = "{\"type\":\"object\",\"properties\":{" +
                            "\"topic\":{\"type\":\"string\",\"description\":\"What to look for: a short " +
                            "noun phrase of 1-3 words (e.g. budget, Cuba, AI), no synonyms or explanations; " +
                            "an empty string returns today's top stories.\"}," +
                            "\"limit\":{\"type\":\"integer\",\"description\":\"Number of story clusters (1-10).\"," +
                            "\"default\":5}," +
                            "\"group\":{\"type\":\"string\",\"enum\":[$groupEnum],\"description\":\"Outlet group. " +
                            "spectrum is UK politics; tech for AI and technology companies; world for " +
                            "international affairs.\"}," +
                            "\"hours\":{\"type\":\"integer\",\"description\":\"How far back to look (hours, 1-336; " +
                            "default 72). Widen to 336 when the topic is older than a few days or the recent " +
                            "window came back empty.\"}}," +
                            "\"required\":[]}"
                    )
                )
            }
            if (settings.searchAvailable) {
                add(
                    ToolDefinition(
                        name = "search",
                        description = "General web search. Use for facts and lookups that are not news coverage.",
                        parametersJson = "{\"type\":\"object\",\"properties\":{" +
                            "\"query\":{\"type\":\"string\",\"description\":\"The search query.\"}," +
                            "\"max_results\":{\"type\":\"integer\",\"description\":\"Results to return (1-10).\"," +
                            "\"default\":5}}," +
                            "\"required\":[\"query\"]}"
                    )
                )
            }
        }

        const val TITLE_LENGTH = 40
        const val MAX_TOOLS_PER_TURN = 3
        const val MAX_SNIPPET_CHARS = 500
        const val MAX_NEWS_SNIPPET_CHARS = 200
        const val NEWS_GROUPS_TTL_MS = 10 * 60 * 1000L
    }
}
