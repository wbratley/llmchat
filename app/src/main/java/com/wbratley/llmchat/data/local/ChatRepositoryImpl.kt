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
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.SearchPolicy
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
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

        // The model only gets web tools when we tell it the protocol (and
        // the user explicitly enabled them for this conversation).
        val systemMessages = if (search?.enabled == true) {
            listOf(
                ChatMessage(
                    id = 0,
                    sessionId = sessionId,
                    role = MessageRole.SYSTEM,
                    parts = listOf(ContentPart.Text(webPrompt(search))),
                    reasoning = null,
                    createdAt = clock.nowMs()
                )
            )
        } else {
            emptyList()
        }

        val answer = StringBuilder()
        val thinking = StringBuilder()
        val searchEvents = mutableListOf<SearchEvent>()
        var failed = false
        var errorMessage: String? = null
        var cancelled = false
        // The sub-stream's Done is held back until the whole reply (possibly
        // several search loop iterations) is finished, then forwarded once.
        var gotDone = false
        // Transcript for follow-up model invocations (the search loop).
        var transcript: List<ChatMessage> = systemMessages + history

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
                gotDone = false

                try {
                    chatApi.stream(server, ChatRequest(model = server.model, messages = transcript)).collect { event ->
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
                if (detector.outcome == WebToolDetector.Outcome.Malformed) {
                    fail("Malformed web tool call from the model")
                    break@outer
                }
                val error = streamError
                if (error != null) {
                    fail(error)
                    break@outer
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
                            followUp = resultsMessage(toolCall.query, results)
                        }

                        ToolKind.NEWS -> {
                            val clusters = newsFetcher.news(
                                searchSettings.newsEndpoint,
                                toolCall.query,
                                minOf(toolCall.maxResults, searchSettings.maxResults)
                            )
                            searchEvents += SearchEvent(
                                toolCall.query,
                                MessageStatus.OK,
                                newsResults(clusters),
                                ToolKind.NEWS
                            )
                            followUp = newsMessage(toolCall.query, clusters)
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
                    fail(
                        if (toolCall.kind == ToolKind.NEWS) {
                            "News feed fetch failed: ${e.message}"
                        } else {
                            "Web search failed: ${e.message}"
                        }
                    )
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

    private fun newsMessage(topic: String, clusters: List<NewsCluster>): String {
        val header = if (topic.isBlank()) {
            "Top stories from the spectrum news feeds right now:"
        } else {
            "News clusters for \"$topic\" from the spectrum news feeds (outlets ordered left to right):"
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
        sb.append(toolReminder(ToolKind.NEWS))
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

    private fun resultsMessage(query: String, results: List<SearchResult>): String {
        if (results.isEmpty()) {
            return "Web search for \"$query\" returned no results. " +
                "Answer the user's original request from your own knowledge, " +
                "or ask for clarification." + toolReminder(ToolKind.SEARCH)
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
        sb.append(toolReminder(ToolKind.SEARCH))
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
         * The system prompt teaching the web-tool protocol, restricted to the
         * tools that are actually configured (an unconfigured tool must never be
         * promised to the model).
         */
        internal fun webPrompt(settings: SearchSettings): String {
            val tools = mutableListOf<String>()
            if (settings.searchAvailable) {
                tools +=
                    "1. General web search — for facts, verification, and anything not in the news:\n" +
                    "```search\n" +
                    "{\"query\": \"your search query\", \"max_results\": 5}\n" +
                    "```\n" +
                    "\"max_results\" is optional (1-10, default 5)."
            }
            if (settings.newsAvailable) {
                tools +=
                    (if (settings.searchAvailable) "2. " else "1. ") +
                    "Spectrum news — live news feeds from 10 UK outlets across the political " +
                    "spectrum (left to right); articles covering the same event are grouped " +
                    "into story clusters:\n" +
                    "```news\n" +
                    "{\"topic\": \"budget\", \"limit\": 5}\n" +
                    "```\n" +
                    "\"topic\" may be empty (\"\") for today's top stories across the spectrum. " +
                    "\"limit\" is the number of story clusters (1-10, default 5)."
            }
            return "Web access is enabled for this conversation. You have web tools:\n\n" +
                tools.joinToString("\n\n") +
                "\n\nRules:\n" +
                "- Emit at most one tool block (search or news) per response, " +
                "placed at the end of your message.\n" +
                "- The block must contain only the JSON object, nothing else.\n" +
                "- After your block, the results arrive in a follow-up message; " +
                "then answer the user's original request, citing URLs and outlets where useful.\n" +
                "- Use news when the user asks about current events, headlines, coverage, or how " +
                "different papers frame a story; use search for facts and other web lookups.\n" +
                "- If you do not need the web, answer normally without a block."
        }

        const val TITLE_LENGTH = 40
        const val MAX_TOOLS_PER_TURN = 3
        const val MAX_SNIPPET_CHARS = 500
        const val MAX_NEWS_SNIPPET_CHARS = 200
    }
}
