@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.FakeNewsFetcher
import com.wbratley.llmchat.domain.FakeWebSearcher
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.NewsArticle
import com.wbratley.llmchat.domain.NewsCluster
import com.wbratley.llmchat.domain.NewsGroup
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.ToolCallRecord
import com.wbratley.llmchat.domain.ToolKind
import com.wbratley.llmchat.domain.WallClock
import com.wbratley.llmchat.domain.WebToolDetector
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val contentPartList: KSerializer<List<ContentPart>> = serializer()

private fun String.toTextPart(): String = com.wbratley.llmchat.data.local.json
    .decodeFromString(contentPartList, this)
    .filterIsInstance<ContentPart.Text>()
    .joinToString("") { it.text }

/** One fenced ```search block, split across several chunks. */
private val fenceScript: List<ChatEvent> = listOf(
    ChatEvent.Token("Let me check. "),
    ChatEvent.Token("```search\n"),
    ChatEvent.Token("{\n\"query\": \"solar power cost\",\n\"max_results\": 3\n}\n"),
    ChatEvent.Token("```"),
    ChatEvent.Done
)

/** One fenced ```news block, split across several chunks. */
private val newsFenceScript: List<ChatEvent> = listOf(
    ChatEvent.Token("```news\n"),
    ChatEvent.Token("{\n\"topic\": \"budget\",\n\"limit\": 3\n}\n"),
    ChatEvent.Token("```"),
    ChatEvent.Done
)

private val budgetClusters = listOf(
    NewsCluster(
        articles = listOf(
            NewsArticle(
                "The Independent",
                "Left",
                "Tax bill lands in Parliament",
                "https://left.example/1",
                "The bill raises taxes."
            ),
            NewsArticle("Daily Mail", "Right", "Government unveils tax plan", "https://right.example/2", null)
        )
    )
)

class ChatRepositoryImplTest {

    private val sessionDao = FakeSessionDao()
    private val messageDao = FakeMessageDao()
    private val searchEventDao = FakeSearchEventDao()
    private val api = FakeChatApi()
    private val searcher = FakeWebSearcher()
    private val newsFetcher = FakeNewsFetcher()
    private val clock: WallClock = WallClock { 1000L }

    // Text protocol by default here; the native-calling tests opt in explicitly.
    private val settings = ServerSettings("http://test", "model-a", null, nativeToolCalls = false)
    private val searchOn = SearchSettings("http://search", 5, emptyList(), emptyList())
    private val newsOn = SearchSettings("http://search", 5, emptyList(), emptyList(), "http://news")

    private lateinit var repo: ChatRepositoryImpl

    @Before
    fun setUp() {
        // Unconfined so the write-scope finalization runs synchronously on the
        // test thread (deterministic without waiting on a real IO pool).
        repo = ChatRepositoryImpl(
            sessionDao,
            messageDao,
            searchEventDao,
            api,
            searcher,
            newsFetcher,
            clock,
            writeDispatcher = Dispatchers.Unconfined
        )
    }

    @Test
    fun createSession_persistsUntitledSession() = runTest {
        val id = repo.createSession()

        assertEquals(1L, id)
        val session = sessionDao.sessions.single()
        assertEquals(null, session.title)
        assertEquals(1000L, session.createdAt)
        assertEquals(false, session.searchEnabled)
    }

    @Test
    fun send_persistsUserMessageThenAssistantMessage() = runTest {
        api.scripts += listOf(
            ChatEvent.Thinking("hmm"),
            ChatEvent.Token("Hel"),
            ChatEvent.Token("lo"),
            ChatEvent.Done
        )

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, null, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(
            listOf(
                ChatEvent.Thinking("hmm"),
                ChatEvent.Token("Hel"),
                ChatEvent.Token("lo"),
                ChatEvent.Done
            ),
            events
        )

        assertEquals(2, messageDao.inserted.size)
        val user = messageDao.inserted[0]
        assertEquals("USER", user.role)
        assertEquals(1L, user.sessionId)
        assertEquals("hi", user.partsJson.toTextPart())

        val assistant = messageDao.inserted[1]
        assertEquals("ASSISTANT", assistant.role)
        assertEquals("Hello", assistant.partsJson.toTextPart())
        assertEquals("hmm", assistant.reasoning)
        assertEquals("OK", assistant.status)
    }

    @Test
    fun send_completesCleanly_withAsyncWriteScope() = runTest {
        // Regression: the block must close the channel before it returns. If it
        // returns with the channel still open, callbackFlow throws
        // IllegalStateException after completion, which on-device was swallowed
        // by the ViewModel and surfaced as a spurious error after every turn.
        val asyncRepo = ChatRepositoryImpl(
            sessionDao,
            messageDao,
            searchEventDao,
            api,
            searcher,
            newsFetcher,
            clock,
            writeDispatcher = Dispatchers.IO
        )
        api.scripts += listOf(ChatEvent.Token("hi"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        asyncRepo.send(1L, settings, null, listOf(ContentPart.Text("q"))).collect { events += it }

        // Persistence runs on the real IO pool; await it (bounded).
        val deadline = System.currentTimeMillis() + 5_000
        while (messageDao.inserted.size < 2 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }

        assertEquals(
            listOf<ChatEvent>(ChatEvent.Token("hi"), ChatEvent.Done),
            events
        )
        assertEquals(2, messageDao.inserted.size)
        assertEquals("OK", messageDao.inserted[1].status)
    }

    @Test
    fun send_marksAssistantFailed_onError() = runTest {
        api.scripts += listOf(ChatEvent.Error("server exploded"))

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(2L, settings, null, listOf(ContentPart.Text("go"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(listOf<ChatEvent>(ChatEvent.Error("server exploded")), events)

        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
        assertEquals("ASSISTANT", assistant.role)
    }

    @Test
    fun send_titlesSessionFromFirstUserText() = runTest {
        sessionDao.sessions += SessionEntity(3L, null, 1L, 1L, searchEnabled = false)
        api.scripts += listOf(ChatEvent.Token("ok"), ChatEvent.Done)

        launch {
            repo.send(
                3L,
                settings,
                null,
                listOf(
                    ContentPart.Text("This is a rather long first user message that goes on and on")
                )
            ).collect { }
        }
        advanceUntilIdle()

        val session = sessionDao.sessions.single { it.id == 3L }
        assertEquals("This is a rather long first user message", session.title)
    }

    @Test
    fun send_cancellation_keepsPartialAnswer() = runTest {
        api.scripts += listOf(ChatEvent.Token("partial"))
        api.hangAfterScript = true

        val events = mutableListOf<ChatEvent>()
        val job = launch {
            repo.send(4L, settings, null, listOf(ContentPart.Text("q"))).collect { events += it }
        }
        advanceUntilIdle()
        assertEquals(listOf<ChatEvent>(ChatEvent.Token("partial")), events)

        job.cancel()
        advanceUntilIdle()

        // The partial answer must be persisted even though the collector is
        // cancelled (the write scope survives).
        assertEquals(2, messageDao.inserted.size)
        val assistant = messageDao.inserted[1]
        assertEquals("partial", assistant.partsJson.toTextPart())
        assertEquals("OK", assistant.status)
    }

    @Test
    fun send_requestsApiWithHistoryIncludingNewUserMessage() = runTest {
        val seeded = MessageEntity(
            id = 10,
            sessionId = 5L,
            role = "USER",
            partsJson = "[]",
            reasoning = null,
            createdAt = 1L,
            status = "OK"
        )
        messageDao.inserted += seeded

        launch {
            repo.send(
                5L,
                ServerSettings("http://test", "the-model", null),
                null,
                listOf(ContentPart.Text("second"))
            ).collect { }
        }
        advanceUntilIdle()

        val request = api.requests.single()
        assertEquals("the-model", request.model)
        val history = request.messages
        assertEquals(2, history.size)
        assertEquals(MessageRole.USER, history[0].role)
        assertEquals(MessageRole.USER, history[1].role)

        val sentUser = messageDao.inserted.first { it.role == "USER" && it.id != 10L }
        assertEquals("second", sentUser.partsJson.toTextPart())
    }

    @Test
    fun retry_removesFailedPlaceholderAndPersistsNewReply() = runTest {
        val user = MessageEntity(1L, 6L, "USER", "[]", null, 1L, "OK")
        val failed = MessageEntity(2L, 6L, "ASSISTANT", "[]", null, 2L, "FAILED")
        messageDao.inserted += user
        messageDao.inserted += failed

        api.scripts += listOf(ChatEvent.Token("retry-ok"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.retry(6L, settings, null, failed.id).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(
            listOf<ChatEvent>(ChatEvent.Token("retry-ok"), ChatEvent.Done),
            events
        )

        // The failed placeholder is gone; the new reply is OK.
        assertTrue(messageDao.inserted.none { it.id == 2L })
        val assistants = messageDao.inserted.filter { it.role == "ASSISTANT" }
        assertEquals(1, assistants.size)
        assertEquals("retry-ok", assistants.single().partsJson.toTextPart())
        assertEquals("OK", assistants.single().status)

        // Retry must not insert another user message, and the request history
        // is the conversation as it stands (the placeholder already removed).
        assertEquals(1, messageDao.inserted.count { it.role == "USER" })
        val history = api.requests.single().messages
        assertEquals(listOf<MessageRole>(MessageRole.USER), history.map { it.role })
    }

    @Test
    fun sessions_and_messages_mapEntities() = runTest {
        val sessionEntity = SessionEntity(1, "t", 1, 2, searchEnabled = false)
        sessionDao.sessions += sessionEntity
        val messageEntity = MessageEntity(2, 1L, "ASSISTANT", "[]", null, 3, "OK")
        messageDao.inserted += messageEntity

        val sessions = repo.sessions().first()
        assertEquals(listOf(ChatSession(1, "t", 1, 2)), sessions)

        val messages = repo.messages(1L).first()
        assertEquals(
            listOf(ChatMessage(2, 1L, MessageRole.ASSISTANT, emptyList(), null, 3, MessageStatus.OK)),
            messages
        )
    }

    @Test
    fun deleteSession_removesMessagesAndSession() = runTest {
        sessionDao.sessions += SessionEntity(9L, "t", 1, 2, searchEnabled = false)
        messageDao.inserted += MessageEntity(1L, 9L, "USER", "[]", null, 1L, "OK")
        searchEventDao.events += SearchEventEntity(1L, 9L, 1L, 1L, "q", "OK", "SEARCH", "[]")

        repo.deleteSession(9L)

        assertTrue(sessionDao.sessions.isEmpty())
        assertTrue(messageDao.inserted.isEmpty())
        assertTrue(searchEventDao.events.isEmpty())
    }

    @Test
    fun setSearchEnabled_updatesSession() = runTest {
        val id = repo.createSession()
        repo.setSearchEnabled(id, true)
        assertEquals(true, sessionDao.sessions.single().searchEnabled)
    }

    // --- web search loop -----------------------------------------------------

    @Test
    fun send_searchCall_runsSearchPersistsEventAndReinvokesModel() = runTest {
        searcher.results = listOf(
            SearchResult("Solar 101", "https://example.com/a", "Panel prices dropped 90% in a decade."),
            SearchResult("Cost per kWh", "https://example.org/b", "LCOE by country.")
        )
        api.scripts += fenceScript
        api.scripts += listOf(ChatEvent.Token("Panels now cost about $0.03/kWh."), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("How much is solar?"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(
            listOf(
                ChatEvent.Token("Let me check. "),
                ChatEvent.SearchStarted("solar power cost", ToolKind.SEARCH),
                ChatEvent.Token("Panels now cost about $0.03/kWh."),
                ChatEvent.Done
            ),
            events
        )

        // The search went to the configured endpoint only.
        assertEquals(1, searcher.calls.size)
        assertEquals("http://search", searcher.calls.single().first)
        assertEquals("solar power cost", searcher.calls.single().second)
        assertEquals(3, searcher.calls.single().third) // the model's max_results

        // Logged, attached to the persisted reply.
        val event = searchEventDao.events.single()
        assertEquals("solar power cost", event.query)
        assertEquals("OK", event.status)
        assertEquals(2L, event.messageId)
        assertTrue(event.resultsJson.contains("https://example.com/a"))

        val assistant = messageDao.inserted[1]
        assertEquals("OK", assistant.status)
        assertEquals("Let me check. Panels now cost about $0.03/kWh.", assistant.partsJson.toTextPart())

        // The model was re-invoked with the protocol, its own text, the
        // original question, and the results.
        val first = api.requests[0]
        assertEquals(MessageRole.SYSTEM, first.messages.first().role)
        val second = api.requests[1]
        assertEquals(4, second.messages.size)
        assertEquals(MessageRole.SYSTEM, second.messages[0].role)
        assertEquals(MessageRole.USER, second.messages[1].role)
        assertEquals(MessageRole.ASSISTANT, second.messages[2].role)
        assertEquals(MessageRole.USER, second.messages[3].role)
        val resultsText = second.messages[3].parts.filterIsInstance<ContentPart.Text>().single().text
        assertTrue(resultsText.contains("https://example.com/a"))
        assertTrue(resultsText.contains("Panel prices dropped 90% in a decade."))
    }

    @Test
    fun send_searchCallWithoutPermit_fails() = runTest {
        api.scripts += fenceScript

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, null, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertTrue(events.contains(ChatEvent.Error("Web search is not available")))
        assertTrue(events.contains(ChatEvent.SearchStarted("solar power cost", ToolKind.SEARCH)))
        assertTrue(searcher.calls.isEmpty())
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    @Test
    fun send_searchCap_stopsAfterThree() = runTest {
        api.scripts += fenceScript
        api.scripts += fenceScript
        api.scripts += fenceScript
        api.scripts += fenceScript

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(3, searcher.calls.size)
        assertEquals(3, searchEventDao.events.size)
        assertTrue(events.contains(ChatEvent.Error("Web tool limit reached for this reply")))
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    @Test
    fun send_searcherFailure_logsFailedEventAndFailsMessage() = runTest {
        searcher.shouldThrow = IOException("503")
        api.scripts += fenceScript

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        val event = searchEventDao.events.single()
        assertEquals("solar power cost", event.query)
        assertEquals("FAILED", event.status)
        assertTrue(events.any { it is ChatEvent.Error && it.message.startsWith("Web search failed") })
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    @Test
    fun send_malformedSearchBlock_failsMessage() = runTest {
        api.scripts += listOf(
            ChatEvent.Token("```search\n"),
            ChatEvent.Token("this is not json at all"),
            ChatEvent.Done
        )

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertTrue(events.contains(ChatEvent.Error("Malformed web tool call from the model")))
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    @Test
    fun send_searchResultsFilteredByBlockedDomain() = runTest {
        searcher.results = listOf(
            SearchResult("Bad", "https://evil.example/x", "blocked"),
            SearchResult("Good", "https://ok.example/y", "fine")
        )
        val blocked = SearchSettings("http://search", 5, emptyList(), listOf("evil.example"))
        api.scripts += fenceScript
        api.scripts += listOf(ChatEvent.Token("ok"), ChatEvent.Done)

        launch {
            repo.send(1L, settings, blocked, listOf(ContentPart.Text("hi"))).collect { }
        }
        advanceUntilIdle()

        val event = searchEventDao.events.single()
        assertTrue(event.resultsJson.contains("https://ok.example/y"))
        assertTrue(!event.resultsJson.contains("evil.example"))

        val second = api.requests[1]
        val resultsText = second.messages.last().parts.filterIsInstance<ContentPart.Text>().single().text
        assertTrue(resultsText.contains("https://ok.example/y"))
        assertTrue(!resultsText.contains("evil.example"))
    }

    @Test
    fun send_searchEventsAppearOnMessageFlow() = runTest {
        searcher.results = listOf(SearchResult("A", "https://example.com/a", "s"))
        api.scripts += fenceScript
        api.scripts += listOf(ChatEvent.Token("done"), ChatEvent.Done)

        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("hi"))).collect { }
        }
        advanceUntilIdle()

        val messages = repo.messages(1L).first()
        val assistant = messages.filter { it.role == MessageRole.ASSISTANT }.single()
        assertEquals(1, assistant.searchEvents.size)
        assertEquals("solar power cost", assistant.searchEvents.single().query)
        assertEquals(MessageStatus.OK, assistant.searchEvents.single().status)
    }

    @Test
    fun send_newsFence_fetchesNewsAndPersistsEvent() = runTest {
        newsFetcher.clusters = budgetClusters
        api.scripts += newsFenceScript
        api.scripts += listOf(ChatEvent.Token("answer"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, newsOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(listOf(Triple("http://news", "budget", 3)), newsFetcher.calls)
        assertTrue(searcher.calls.isEmpty())

        val event = searchEventDao.events.single()
        assertEquals("budget", event.query)
        assertEquals("NEWS", event.kind)
        assertEquals("OK", event.status)
        assertTrue(event.resultsJson.contains("https://left.example/1"))
        assertTrue(event.resultsJson.contains("Left"))

        // The transcript fed back to the model names outlets and URLs.
        val second = api.requests[1]
        val resultsText = second.messages.last().parts.filterIsInstance<ContentPart.Text>().single().text
        assertTrue(resultsText.contains("Tax bill lands in Parliament"))
        assertTrue(resultsText.contains("https://left.example/1"))
        assertTrue(resultsText.contains("[Left]"))

        val messages = repo.messages(1L).first()
        val assistant = messages.filter { it.role == MessageRole.ASSISTANT }.single()
        assertEquals(ToolKind.NEWS, assistant.searchEvents.single().kind)
        assertEquals(MessageStatus.OK, assistant.searchEvents.single().status)
    }

    @Test
    fun send_newsFenceWithoutNewsEndpoint_fails() = runTest {
        api.scripts += newsFenceScript

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, searchOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        assertTrue(events.contains(ChatEvent.Error("News feeds are not available")))
        assertTrue(events.contains(ChatEvent.SearchStarted("budget", ToolKind.NEWS)))
        assertTrue(newsFetcher.calls.isEmpty())
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    @Test
    fun send_newsFetcherFailure_logsFailedEventAndFailsMessage() = runTest {
        newsFetcher.shouldThrow = IOException("503")
        api.scripts += newsFenceScript

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, newsOn, listOf(ContentPart.Text("hi"))).collect { events += it }
        }
        advanceUntilIdle()

        val event = searchEventDao.events.single()
        assertEquals("budget", event.query)
        assertEquals("NEWS", event.kind)
        assertEquals("FAILED", event.status)
        assertTrue(events.any { it is ChatEvent.Error && it.message.startsWith("News feed fetch failed") })
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
    }

    // --- issue #1: the protocol reminder must name the native tags ---

    @Test
    fun toolReminder_namesTheNativeTagsAndShowsTheFencedExample() = runTest {
        newsFetcher.clusters = budgetClusters
        api.scripts += newsFenceScript
        api.scripts += listOf(ChatEvent.Token("ok"), ChatEvent.Done)

        launch { repo.send(1L, settings, newsOn, listOf(ContentPart.Text("budget?"))).collect {} }
        advanceUntilIdle()

        val reminder = api.requests[1].messages.last().parts.filterIsInstance<ContentPart.Text>().single().text
        assertTrue(reminder.contains(WebToolDetector.NATIVE_OPEN))
        assertTrue(reminder.contains(WebToolDetector.NATIVE_CLOSE))
        assertTrue(reminder.contains("```news\n{\"topic\": \"budget\", \"limit\": 5}\n```"))
        // The exact corruption that shipped once: tag names gone, bare "</>".
        assertTrue(!reminder.contains("</>"))
    }

    // --- issue #2: the model's native tool-call format is understood ---

    @Test
    fun send_nativeXmlNewsCall_runsNewsPersistsEventAndReinvokesModel() = runTest {
        newsFetcher.clusters = budgetClusters
        // Exactly the bytes found in the emulator DB (messages 34/36/38),
        // chunked as the server delivered them.
        api.scripts += listOf(
            ChatEvent.Token("${WebToolDetector.NATIVE_OPEN}\n"),
            ChatEvent.Token("news\n{\"topic\": \"\", \"limit\": 1}\n"),
            ChatEvent.Token("</news>"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("Top stories…"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, settings, newsOn, listOf(ContentPart.Text("top stories?"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(
            listOf(ChatEvent.SearchStarted("", ToolKind.NEWS), ChatEvent.Token("Top stories…"), ChatEvent.Done),
            events
        )
        assertEquals(listOf(Triple("http://news", "", 1)), newsFetcher.calls)
        val event = searchEventDao.events.single()
        assertEquals("NEWS", event.kind)
        assertEquals("OK", event.status)
        val assistant = messageDao.inserted[1]
        assertEquals("OK", assistant.status)
        assertEquals("Top stories…", assistant.partsJson.toTextPart())
        // The model's raw markup is not echoed back as its own (assistant) turn;
        // only the protocol reminder (user role) legitimately names the tag.
        val echoed = api.requests[1].messages
            .filter { it.role == MessageRole.ASSISTANT }
            .any { m -> m.parts.any { p -> p is ContentPart.Text && p.text.contains(WebToolDetector.NATIVE_OPEN) } }
        assertTrue(!echoed)
    }

    @Test
    fun send_nativeXmlCallThatDoesNotParse_failsWithReasonInsteadOfOk() = runTest {
        api.scripts += listOf(
            ChatEvent.Token("Sure. ${WebToolDetector.NATIVE_OPEN}\nweather\n{\"city\": \"Oslo\"}\n</weather>"),
            ChatEvent.Done
        )

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, settings, searchOn, listOf(ContentPart.Text("weather?"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(
            listOf(ChatEvent.Token("Sure. "), ChatEvent.Error("Malformed web tool call from the model")),
            events
        )
        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
        assertEquals("Malformed web tool call from the model", assistant.error)
    }

    /** llama.cpp's tool-call parser leaks the native block as bare JSON (3/3 samples against the live server). */
    @Test
    fun send_bareJsonCall_runsToolPersistsEventAndNothingLeaksIntoUiOrTranscript() = runTest {
        newsFetcher.clusters = budgetClusters
        api.scripts += listOf(
            ChatEvent.Thinking("use the news tool"),
            ChatEvent.Token("{\"top"),
            ChatEvent.Token("ic\": \"\", \"limit\": 1}"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("Here are today's stories."), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, newsOn, listOf(ContentPart.Text("top stories?")).let { it }).collect {
                events +=
                    it
            }
        }
        advanceUntilIdle()

        assertEquals(
            listOf(
                ChatEvent.Thinking("use the news tool"),
                ChatEvent.SearchStarted("", ToolKind.NEWS),
                ChatEvent.Token("Here are today's stories."),
                ChatEvent.Done
            ),
            events
        )
        assertEquals(Triple("http://news", "", 1), newsFetcher.calls.single())
        assertEquals("NEWS", searchEventDao.events.single().kind)
        assertEquals("OK", messageDao.inserted[1].status)
        assertEquals("Here are today's stories.", messageDao.inserted[1].partsJson.toTextPart())
        assertEquals(
            "",
            api.requests[1].messages[2].parts.filterIsInstance<ContentPart.Text>().joinToString("") {
                it.text
            }
        )
    }

    // --- native function calling (OpenAI tools): the server parses the model's call ---

    private val nativeSettings = settings.copy(nativeToolCalls = true)

    @Test
    fun send_nativeToolCall_executesToolAndReinvokesWithToolMessages() = runTest {
        newsFetcher.clusters = budgetClusters
        api.scripts += listOf(
            ChatEvent.Thinking("need the news"),
            ChatEvent.ToolCall("call_1", "news", "{\"topic\": \"budget\", \"limit\": 2}"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("Budget coverage below."), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("budget?"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(
            listOf(
                ChatEvent.Thinking("need the news"),
                ChatEvent.SearchStarted("budget", ToolKind.NEWS),
                ChatEvent.Token("Budget coverage below."),
                ChatEvent.Done
            ),
            events
        )
        assertEquals(Triple("http://news", "budget", 2), newsFetcher.calls.single())
        assertEquals("NEWS", searchEventDao.events.single().kind)
        assertEquals("OK", messageDao.inserted[1].status)
        assertEquals("Budget coverage below.", messageDao.inserted[1].partsJson.toTextPart())

        // Declared to the server on both requests; system prompt is the native one.
        assertTrue(api.requests[0].tools.any { it.name == "news" } && api.requests[0].tools.any { it.name == "search" })
        assertTrue(
            !api.requests[0].messages.first().parts.filterIsInstance<ContentPart.Text>().single().text.contains("```")
        )
        // The re-invocation carries the assistant's tool call and a tool result with the matching id.
        val second = api.requests[1].messages
        val assistant = second.filter { it.role == MessageRole.ASSISTANT }.single()
        assertEquals(
            listOf(ToolCallRecord("call_1", "news", "{\"topic\": \"budget\", \"limit\": 2}")),
            assistant.toolCalls
        )
        val tool = second.filter { it.role == MessageRole.TOOL }.single()
        assertEquals("call_1", tool.toolCallId)
        assertTrue(
            tool.parts.filterIsInstance<ContentPart.Text>().single().text.contains("Tax bill lands in Parliament")
        )
        // No fence reminder in native mode.
        assertTrue(
            second.none { m ->
                m.parts.any { p ->
                    p is ContentPart.Text &&
                        p.text.contains("Reminder: a tool block")
                }
            }
        )
    }

    @Test
    fun send_parallelNativeCalls_runsBothWithinCap() = runTest {
        newsFetcher.clusters = budgetClusters
        searcher.results = listOf(SearchResult("R", "https://example.com/r", null))
        api.scripts += listOf(
            ChatEvent.ToolCall("c1", "news", "{\"topic\": \"\"}"),
            ChatEvent.ToolCall("c2", "search", "{\"query\": \"budget\", \"max_results\": 1}"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("done"), ChatEvent.Done)

        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("go"))).collect {} }
        advanceUntilIdle()

        assertEquals(1, newsFetcher.calls.size)
        assertEquals(1, searcher.calls.size)
        assertEquals(setOf("NEWS", "SEARCH"), searchEventDao.events.map { it.kind }.toSet())
        val third = api.requests[1].messages
        assertEquals(2, third.filter { it.role == MessageRole.TOOL }.size)
        assertEquals(listOf("c1", "c2"), third.filter { it.role == MessageRole.TOOL }.map { it.toolCallId })
    }

    @Test
    fun send_fourParallelNativeCalls_runsThreeAndTellsTheModelAboutTheFourth() = runTest {
        newsFetcher.clusters = budgetClusters
        api.scripts += listOf(
            ChatEvent.ToolCall("c1", "news", "{\"topic\": \"a\"}"),
            ChatEvent.ToolCall("c2", "news", "{\"topic\": \"b\"}"),
            ChatEvent.ToolCall("c3", "news", "{\"topic\": \"c\"}"),
            ChatEvent.ToolCall("c4", "news", "{\"topic\": \"d\"}"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("best I have"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("go"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(3, newsFetcher.calls.size)
        assertEquals(3, searchEventDao.events.size)
        assertEquals(ChatEvent.Token("best I have"), events[events.indexOfLast { it is ChatEvent.Token }])
        assertEquals("OK", messageDao.inserted[1].status)
        val toolMessages = api.requests[1].messages.filter { it.role == MessageRole.TOOL }
        assertEquals(listOf("c1", "c2", "c3", "c4"), toolMessages.map { it.toolCallId })
        assertTrue(
            toolMessages.last().parts.filterIsInstance<ContentPart.Text>().single().text.startsWith("Not executed")
        )
    }

    @Test
    fun send_nativeNewsCall_passesGroupAndHoursAndDeclaresDiscoveredGroups() = runTest {
        newsFetcher.clusters = budgetClusters
        newsFetcher.groups = listOf(NewsGroup.SPECTRUM, NewsGroup("tech", "Technology", "AI and software."))
        api.scripts += listOf(
            ChatEvent.ToolCall("c1", "news", "{\"topic\": \"Anthropic\", \"group\": \"tech\", \"hours\": 336}"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("The Verge: Anthropic removes…"), ChatEvent.Done)

        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("anthropic?"))).collect {} }
        advanceUntilIdle()

        // The tool the model saw lists the service's groups, with their descriptions.
        val newsTool = api.requests[0].tools.single { it.name == "news" }
        assertTrue(newsTool.parametersJson.contains("\"enum\":[\"spectrum\", \"tech\"]"))
        assertTrue(newsTool.description.contains("tech = AI and software."))
        // The model's group and window reached the fetcher.
        assertEquals(
            mapOf("endpoint" to "http://news", "topic" to "Anthropic", "group" to "tech", "hours" to "336"),
            newsFetcher.newsCalls.single()
        )
        assertEquals("OK", messageDao.inserted[1].status)
        val tool = api.requests[1].messages.single { it.role == MessageRole.TOOL }
        assertTrue(
            tool.parts.filterIsInstance<ContentPart.Text>().single().text.startsWith(
                "News clusters for \"Anthropic\" from the tech news feeds:"
            )
        )
    }

    @Test
    fun send_groupsUnavailable_declaresOnlyTheSpectrumGroup() = runTest {
        newsFetcher.groupsError = java.io.IOException("HTTP 404")
        newsFetcher.clusters = budgetClusters
        api.scripts += listOf(ChatEvent.ToolCall("c1", "news", "{\"topic\": \"budget\"}"), ChatEvent.Done)
        api.scripts += listOf(ChatEvent.Token("ok"), ChatEvent.Done)

        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("budget?"))).collect {} }
        advanceUntilIdle()

        val newsTool = api.requests[0].tools.single { it.name == "news" }
        assertTrue(newsTool.parametersJson.contains("\"enum\":[\"spectrum\"]"))
        assertEquals("spectrum", newsFetcher.newsCalls.single()["group"])
    }

    @Test
    fun send_nativeCallForUnknownTool_failsWithReason() = runTest {
        api.scripts += listOf(ChatEvent.ToolCall("c1", "weather", "{\"city\": \"Oslo\"}"), ChatEvent.Done)

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("weather?"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(listOf<ChatEvent>(ChatEvent.Error("The model asked for an unavailable tool (weather)")), events)
        assertEquals("FAILED", messageDao.inserted[1].status)
    }

    @Test
    fun send_serverRejectsTools_fallsBackToTextProtocolAndRemembersTheServer() = runTest {
        api.rejectTools = "HTTP 400: Model does not support tools"
        // Attempt 1 (native) is rejected by the fake; attempt 2 uses the fence script; attempt 3 answers.
        api.scripts += newsFenceScript
        api.scripts += listOf(ChatEvent.Token("answer"), ChatEvent.Done)
        newsFetcher.clusters = budgetClusters

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("budget?"))).collect { events += it } }
        advanceUntilIdle()

        assertEquals(
            listOf(ChatEvent.SearchStarted("budget", ToolKind.NEWS), ChatEvent.Token("answer"), ChatEvent.Done),
            events
        )
        assertTrue(api.requests[0].tools.isNotEmpty()) // native first
        assertTrue(api.requests[1].tools.isEmpty()) // then the text protocol
        assertTrue(
            api.requests[1].messages.first().parts.filterIsInstance<ContentPart.Text>().single().text.contains(
                "```news"
            )
        )
        assertEquals("OK", messageDao.inserted[1].status)

        // Next turn on the same server goes straight to the text protocol.
        api.scripts += listOf(ChatEvent.Token("second"), ChatEvent.Done)
        launch { repo.send(1L, nativeSettings, newsOn, listOf(ContentPart.Text("again"))).collect {} }
        advanceUntilIdle()
        assertTrue(api.requests[3].tools.isEmpty())
    }

    // --- issue #4: text held back as a possible opener is released at stream end ---

    @Test
    fun send_trailingCodeFenceIsKeptInReply() = runTest {
        api.scripts += listOf(
            ChatEvent.Token("Example:\n```kotlin\nval x = 1\n```"),
            ChatEvent.Done
        )

        val events = mutableListOf<ChatEvent>()
        launch { repo.send(1L, settings, null, listOf(ContentPart.Text("code?"))).collect { events += it } }
        advanceUntilIdle()

        val shown = events.filterIsInstance<ChatEvent.Token>().joinToString("") { it.text }
        assertEquals("Example:\n```kotlin\nval x = 1\n```", shown)
        assertEquals(shown, messageDao.inserted[1].partsJson.toTextPart())
    }

    // --- issue #5: multi-tool turns must not repeat earlier text on the transcript ---

    @Test
    fun send_twoToolTurn_transcriptCarriesEachIterationsTextOnce() = runTest {
        searcher.results = listOf(SearchResult("R", "https://example.com/r", null))
        api.scripts += listOf(
            ChatEvent.Token("First, "),
            ChatEvent.Token("```search\n{\"query\": \"a\"}\n```"),
            ChatEvent.Done
        )
        api.scripts += listOf(
            ChatEvent.Token("then "),
            ChatEvent.Token("```search\n{\"query\": \"b\"}\n```"),
            ChatEvent.Done
        )
        api.scripts += listOf(ChatEvent.Token("done."), ChatEvent.Done)

        launch { repo.send(1L, settings, searchOn, listOf(ContentPart.Text("go"))).collect {} }
        advanceUntilIdle()

        val third = api.requests[2].messages
        val assistantTexts = third.filter { it.role == MessageRole.ASSISTANT }.map { m ->
            m.parts.filterIsInstance<ContentPart.Text>().joinToString("") { p -> p.text }
        }
        assertEquals(listOf("First, ", "then "), assistantTexts)
        // The persisted reply is the whole visible answer, in order.
        assertEquals("First, then done.", messageDao.inserted[1].partsJson.toTextPart())
    }

    // --- issue #6: the failure reason is persisted per message ---

    @Test
    fun send_errorReasonIsPersistedOnTheFailedMessage() = runTest {
        api.scripts += listOf(ChatEvent.Error("HTTP 500: boom"))

        launch { repo.send(1L, settings, null, listOf(ContentPart.Text("hi"))).collect {} }
        advanceUntilIdle()

        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
        assertEquals("HTTP 500: boom", assistant.error)
        assertEquals(null, messageDao.inserted[0].error)
    }

    // --- issue #7: failed replies are not fed back to the model ---

    @Test
    fun send_failedReplyIsNotSentBackAsHistory() = runTest {
        api.scripts += listOf(ChatEvent.Token("half an answer"), ChatEvent.Error("Connection lost"))
        api.scripts += listOf(ChatEvent.Token("fine"), ChatEvent.Done)

        launch { repo.send(1L, settings, null, listOf(ContentPart.Text("one"))).collect {} }
        advanceUntilIdle()
        launch { repo.send(1L, settings, null, listOf(ContentPart.Text("two"))).collect {} }
        advanceUntilIdle()

        val secondRequest = api.requests[1].messages
        assertEquals(listOf(MessageRole.USER, MessageRole.USER), secondRequest.map { it.role })
        assertTrue(secondRequest.none { m -> m.parts.any { p -> p is ContentPart.Text && p.text == "half an answer" } })
        // …while the failed reply is still persisted (shown in the UI).
        assertTrue(messageDao.inserted.any { it.status == "FAILED" && it.partsJson.contains("half an answer") })
    }

    // --- issue #12: retry drops the failed message's logged tool calls too ---

    @Test
    fun retry_removesSearchEventsOfTheFailedMessage() = runTest {
        val failed = MessageEntity(2L, 6L, "ASSISTANT", "[]", null, 2L, "FAILED")
        messageDao.inserted += failed
        searchEventDao.events += SearchEventEntity(1L, 6L, failed.id, 2L, "q", "FAILED", "SEARCH", "[]")
        api.scripts += listOf(ChatEvent.Token("retry-ok"), ChatEvent.Done)

        launch { repo.retry(6L, settings, null, failed.id).collect {} }
        advanceUntilIdle()

        assertTrue(searchEventDao.events.none { it.messageId == failed.id })
    }
}
