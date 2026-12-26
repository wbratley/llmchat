package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.WallClock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit4.MockKRule
import io.mockk.just
import io.mockk.runs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

private val contentPartList: KSerializer<List<ContentPart>> = serializer()

private fun String.toTextPart(): String = com.wbratley.llmchat.data.local.json
    .decodeFromString(contentPartList, this)
    .filterIsInstance<ContentPart.Text>()
    .joinToString("") { it.text }

class ChatRepositoryImplTest {

    @MockK
    private lateinit var sessionDao: SessionDao

    @MockK
    private lateinit var messageDao: MessageDao

    private val api = FakeChatApi()
    private val clock: WallClock = WallClock { 1000L }
    private val settings = ServerSettings("http://test", "model-a", null)

    private val insertedMessages = mutableListOf<MessageEntity>()
    private val insertedSessions = mutableListOf<SessionEntity>()

    @get:Rule
    val mockK: MockKRule = MockKRule(this)

    private lateinit var repo: ChatRepositoryImpl

    @Before
    fun setUp() {
        repo = ChatRepositoryImpl(sessionDao, messageDao, api, clock)
        coEvery { sessionDao.insert(any()) } answers {
            insertedSessions += firstArg<SessionEntity>()
            1L
        }
        coEvery { messageDao.insert(any()) } answers {
            insertedMessages += firstArg<MessageEntity>()
            1L
        }
        coEvery { sessionDao.touch(any(), any<Long>()) } just runs
        coEvery { sessionDao.setTitleIfBlank(any(), any()) } just runs
        coEvery { messageDao.history(any()) } returns emptyList()
        coEvery { messageDao.deleteBySession(any()) } just runs
        coEvery { sessionDao.delete(any()) } just runs
    }

    @Test
    fun createSession_persistsUntitledSession() = runTest {
        val id = repo.createSession()
        assertEquals(1L, id)
        assertEquals(listOf(SessionEntity(0, null, 1000L, 1000L)), insertedSessions)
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

        assertEquals(2, insertedMessages.size)
        val user = insertedMessages[0]
        assertEquals("USER", user.role)
        assertEquals(1L, user.sessionId)
        assertEquals("hi", user.partsJson.toTextPart())

        val assistant = insertedMessages[1]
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

        val assistant = insertedMessages[1]
        assertEquals("FAILED", assistant.status)
        assertEquals("ASSISTANT", assistant.role)
    }

    @Test
    fun send_titlesSessionFromFirstUserText() = runTest {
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

        coVerify { sessionDao.setTitleIfBlank(3L, "This is a rather long first user message") }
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

        assertEquals(2, insertedMessages.size)
        val assistant = insertedMessages[1]
        assertEquals("partial", assistant.partsJson.toTextPart())
        assertEquals("OK", assistant.status)
    }

    @Test
    fun send_requestsApiWithHistoryFromDao() = runTest {
        val seeded = MessageEntity(
            id = 10,
            sessionId = 5L,
            role = "USER",
            partsJson = "[]",
            reasoning = null,
            createdAt = 1L,
            status = "OK"
        )
        coEvery { messageDao.history(any()) } returns listOf(seeded)

        launch {
            repo.send(
                5L,
                ServerSettings("http://test", "the-model", null),
                listOf(ContentPart.Text("second"))
            ).collect {
            }
        }
        advanceUntilIdle()

        val request = api.requests.single()
        assertEquals("the-model", request.model)
        val history = request.messages
        assertEquals(1, history.size)
        assertEquals(MessageRole.USER, history.single().role)

        val user = insertedMessages.first { it.role == "USER" }
        assertEquals("second", user.partsJson.toTextPart())
    }

    @Test
    fun sessions_and_messages_mapEntities() = runTest {
        val sessionEntity = SessionEntity(1, "t", 1, 2)
        every { sessionDao.observeAll() } returns flowOf(listOf(sessionEntity))
        val messageEntity = MessageEntity(2, 1L, "ASSISTANT", "[]", null, 3, "OK")
        every { messageDao.observeAll(1L) } returns flowOf(listOf(messageEntity))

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
        repo.deleteSession(9L)
        coVerify { messageDao.deleteBySession(9L) }
        coVerify { sessionDao.delete(9L) }
    }
}
