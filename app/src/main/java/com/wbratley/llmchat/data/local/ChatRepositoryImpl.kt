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
import com.wbratley.llmchat.domain.SearchBlockDetector
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.SearchPolicy
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.WallClock
import com.wbratley.llmchat.domain.WebSearcher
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
 * Web search (when enabled for the turn via [search]): the model emits a
 * fenced ```search block, which is parsed by [SearchBlockDetector]; the
 * search runs through [webSearcher] (SearXNG only — never arbitrary
 * hosts), is logged in `search_events`, and the model is re-invoked with
 * the results. Bounded by [MAX_SEARCHES_PER_TURN].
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
        messageDao.deleteBySession(sessionId)
        searchEventDao.deleteBySession(sessionId)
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
            // Retry: drop the failed placeholder before streaming the new reply.
            messageDao.deleteById(failedMessageId ?: 0L)
        }

        val history = messageDao.history(sessionId).map { it.fromEntity() }

        // The model only searches when we tell it the protocol (and the user
        // explicitly enabled search for this conversation).
        val systemMessages = if (search?.enabled == true) {
            listOf(
                ChatMessage(
                    id = 0,
                    sessionId = sessionId,
                    role = MessageRole.SYSTEM,
                    parts = listOf(ContentPart.Text(SEARCH_PROMPT)),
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
        var cancelled = false
        // The sub-stream's Done is held back until the whole reply (possibly
        // several search loop iterations) is finished, then forwarded once.
        var gotDone = false
        // Transcript for follow-up model invocations (the search loop).
        var transcript: List<ChatMessage> = systemMessages + history

        try {
            outer@ while (true) {
                val detector = SearchBlockDetector()
                var streamError: String? = null
                var call: SearchBlockDetector.Output.SearchCall? = null
                gotDone = false

                try {
                    chatApi.stream(server, ChatRequest(model = server.model, messages = transcript)).collect { event ->
                        when (event) {
                            is ChatEvent.Token -> detector.accept(event.text).forEach { out ->
                                when (out) {
                                    is SearchBlockDetector.Output.Text -> {
                                        answer.append(out.text)
                                        send(ChatEvent.Token(out.text))
                                    }

                                    is SearchBlockDetector.Output.SearchCall -> {
                                        call = out
                                        send(ChatEvent.SearchStarted(out.query))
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
                if (detector.outcome == SearchBlockDetector.Outcome.Malformed) {
                    failed = true
                    send(ChatEvent.Error("Malformed search call from the model"))
                    break@outer
                }
                val error = streamError
                if (error != null) {
                    failed = true
                    send(ChatEvent.Error(error))
                    break@outer
                }
                val searchCall = call ?: break@outer

                val searchSettings = search
                if (searchSettings == null || !searchSettings.enabled) {
                    failed = true
                    send(ChatEvent.Error("Web search is not available"))
                    break@outer
                }
                if (searchEvents.size >= MAX_SEARCHES_PER_TURN) {
                    failed = true
                    send(ChatEvent.Error("Web search limit reached for this reply"))
                    break@outer
                }

                val policy = SearchPolicy(
                    searchSettings.allowedDomains.toSet(),
                    searchSettings.blockedDomains.toSet()
                )
                var results: List<SearchResult>? = null
                var searchFailed = false
                try {
                    results = policy.filter(
                        webSearcher.search(
                            searchSettings.endpoint,
                            searchCall.query,
                            minOf(searchCall.maxResults, searchSettings.maxResults)
                        )
                    )
                } catch (e: CancellationException) {
                    cancelled = true
                } catch (e: Exception) {
                    searchFailed = true
                    searchEvents += SearchEvent(searchCall.query, MessageStatus.FAILED, emptyList())
                    failed = true
                    send(ChatEvent.Error("Web search failed: ${e.message}"))
                }
                if (cancelled || searchFailed) break@outer
                val okResults = results!!
                searchEvents += SearchEvent(searchCall.query, MessageStatus.OK, okResults)

                // Re-invoke the model: its own answer so far, then the
                // results as a user-role message (works with any server).
                transcript = transcript +
                    ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        parts = if (answer.isEmpty()) {
                            emptyList()
                        } else {
                            listOf(ContentPart.Text(answer.toString()))
                        },
                        reasoning = null,
                        createdAt = clock.nowMs()
                    ) +
                    ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.USER,
                        parts = listOf(ContentPart.Text(resultsMessage(searchCall.query, okResults))),
                        reasoning = null,
                        createdAt = clock.nowMs()
                    )
            }
            if (gotDone) {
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
                        status = if (failed) MessageStatus.FAILED else MessageStatus.OK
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

    private fun resultsMessage(query: String, results: List<SearchResult>): String {
        if (results.isEmpty()) {
            return "Web search for \"$query\" returned no results. " +
                "Answer the user's original request from your own knowledge, " +
                "or ask for clarification."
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
        return sb.toString()
    }

    private suspend fun autoTitleSession(sessionId: Long, parts: List<ContentPart>) {
        val raw = parts.filterIsInstance<ContentPart.Text>().firstOrNull()?.text.orEmpty()
        val title = raw.replace('\n', ' ').trim().take(TITLE_LENGTH).trimEnd()
        if (title.isNotEmpty()) {
            sessionDao.setTitleIfBlank(sessionId, title)
        }
    }

    private companion object {
        const val TITLE_LENGTH = 40
        const val MAX_SEARCHES_PER_TURN = 3
        const val MAX_SNIPPET_CHARS = 500

        const val SEARCH_PROMPT =
            "Web search is enabled for this conversation.\n" +
                "When you need information from the web, emit exactly one fenced block " +
                "in this exact form, then stop:\n\n" +
                "```search\n" +
                "{\"query\": \"your search query\", \"max_results\": 5}\n" +
                "```\n\n" +
                "Rules:\n" +
                "- Emit at most one search block per response, placed at the end of your message.\n" +
                "- The block must contain only the JSON object, nothing else.\n" +
                "- \"max_results\" is optional (1-10, default 5).\n" +
                "- After your search block, the results will arrive in a follow-up message; " +
                "then answer the user's original request, citing URLs where useful.\n" +
                "- If the user asks you to check, verify, or look something up, " +
                "emit a search block.\n" +
                "- If you do not need the web, answer normally without a search block."
    }
}
