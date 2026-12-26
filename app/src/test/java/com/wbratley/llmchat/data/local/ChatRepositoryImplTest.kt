package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.WallClock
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

class ChatRepositoryImplTest {

    private val sessionDao = FakeSessionDao()
    private val messageDao = FakeMessageDao()
    private val api = FakeChatApi()
    private val clock: WallClock = WallClock { 1000L }
    private val settings = ServerSettings("http://test", "model-a", null)

    private lateinit var repo: ChatRepositoryImpl

    @Before
    fun setUp() {
        // Unconfined so the write-scope finalization runs synchronously on the
        // test thread (deterministic without waiting on a real IO pool).
        repo = ChatRepositoryImpl(
            sessionDao,
            messageDao,
            api,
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
    }

    @Test
    fun send_persistsUserMessageThenAssistantMessage() = runTest {
        api.script += listOf(
            ChatEvent.Thinking("hmm"),
            ChatEvent.Token("Hel"),
            ChatEvent.Token("lo"),
            ChatEvent.Done
        )

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(1L, settings, listOf(ContentPart.Text("hi"))).collect { events += it }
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
    fun send_marksAssistantFailed_onError() = runTest {
        api.script += ChatEvent.Error("server exploded")

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.send(2L, settings, listOf(ContentPart.Text("go"))).collect { events += it }
        }
        advanceUntilIdle()

        assertEquals(listOf<ChatEvent>(ChatEvent.Error("server exploded")), events)

        val assistant = messageDao.inserted[1]
        assertEquals("FAILED", assistant.status)
        assertEquals("ASSISTANT", assistant.role)
    }

    @Test
    fun send_titlesSessionFromFirstUserText() = runTest {
        sessionDao.sessions += SessionEntity(3L, null, 1L, 1L)
        api.script += ChatEvent.Token("ok")
        api.script += ChatEvent.Done

        launch {
            repo.send(
                3L,
                settings,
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
        api.script += ChatEvent.Token("partial")
        api.hangAfterScript = true

        val events = mutableListOf<ChatEvent>()
        val job = launch {
            repo.send(4L, settings, listOf(ContentPart.Text("q"))).collect { events += it }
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

        api.script += ChatEvent.Token("retry-ok")
        api.script += ChatEvent.Done

        val events = mutableListOf<ChatEvent>()
        launch {
            repo.retry(6L, settings, failed.id).collect { events += it }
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
        val sessionEntity = SessionEntity(1, "t", 1, 2)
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
        sessionDao.sessions += SessionEntity(9L, "t", 1, 2)
        messageDao.inserted += MessageEntity(1L, 9L, "USER", "[]", null, 1L, "OK")

        repo.deleteSession(9L)

        assertTrue(sessionDao.sessions.isEmpty())
        assertTrue(messageDao.inserted.isEmpty())
    }
}
