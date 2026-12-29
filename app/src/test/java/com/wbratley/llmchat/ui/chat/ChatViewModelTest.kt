package com.wbratley.llmchat.ui.chat

import androidx.lifecycle.SavedStateHandle
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.FakeChatRepository
import com.wbratley.llmchat.domain.FakeSettingsStore
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val repository = FakeChatRepository()
    private val settingsStore = FakeSettingsStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(): ChatViewModel = ChatViewModel(
        SavedStateHandle().apply { set("sessionId", 7L) },
        repository,
        settingsStore
    )

    private fun userMessage(id: Long, text: String): ChatMessage = ChatMessage(
        id = id,
        sessionId = 7L,
        role = MessageRole.USER,
        parts = listOf(ContentPart.Text(text)),
        reasoning = null,
        createdAt = 1L
    )

    private fun assistantMessage(id: Long, text: String, status: MessageStatus = MessageStatus.OK): ChatMessage =
        ChatMessage(
            id = id,
            sessionId = 7L,
            role = MessageRole.ASSISTANT,
            parts = if (text.isEmpty()) emptyList() else listOf(ContentPart.Text(text)),
            reasoning = null,
            createdAt = 2L,
            status = status
        )

    @Test
    fun send_persistsUserMessageAndClearsDraft() = runTest {
        val vm = viewModel()
        repository.script += ChatEvent.Token("Hel")
        repository.script += ChatEvent.Token("lo")
        repository.script += ChatEvent.Done

        vm.onDraftChange("  hi  ")
        vm.send()

        assertEquals(listOf(listOf(ContentPart.Text("hi"))), repository.userMessagesSent)
        val s = vm.state.value
        assertFalse(s.generating)
        assertEquals("", s.draft)
        // The answer itself is owned by the persisted message (repository).
        assertEquals("", s.text)
        assertNull(s.error)
    }

    @Test
    fun streaming_accumulatesTokensAndThinking() = runTest {
        val vm = viewModel()
        repository.script += ChatEvent.Thinking("hmm ")
        repository.script += ChatEvent.Thinking("ok")
        repository.script += ChatEvent.Token("A")
        repository.script += ChatEvent.Token("B")
        repository.hangAfterScript = true

        vm.onDraftChange("q")
        vm.send()

        val s = vm.state.value
        assertTrue(s.generating)
        assertEquals("hmm ok", s.thinking)
        assertEquals("AB", s.text)

        vm.stop()
    }

    @Test
    fun send_ignoredForEmptyDraft() = runTest {
        val vm = viewModel()

        vm.onDraftChange("   ")
        vm.send()

        assertTrue(repository.userMessagesSent.isEmpty())
        assertFalse(vm.state.value.generating)
    }

    @Test
    fun send_ignoredWhileGenerating() = runTest {
        val vm = viewModel()
        repository.hangAfterScript = true

        vm.onDraftChange("one")
        vm.send()
        vm.onDraftChange("two")
        vm.send()

        assertEquals(1, repository.userMessagesSent.size)
        vm.stop()
    }

    @Test
    fun stop_cancelsStreamAndResetsStreamingState() = runTest {
        val vm = viewModel()
        repository.script += ChatEvent.Token("partial")
        repository.hangAfterScript = true

        vm.onDraftChange("q")
        vm.send()
        assertEquals("partial", vm.state.value.text)

        vm.stop()

        val s = vm.state.value
        assertFalse(s.generating)
        assertEquals("", s.text)
        assertEquals("", s.thinking)
        assertNull(s.error)
    }

    @Test
    fun errorEvent_showsMessageAndStopsGenerating() = runTest {
        val vm = viewModel()
        repository.script += ChatEvent.Token("start")
        repository.script += ChatEvent.Error("server exploded")

        vm.onDraftChange("q")
        vm.send()

        val s = vm.state.value
        assertFalse(s.generating)
        assertEquals("server exploded", s.error)
    }

    @Test
    fun retryLast_reStreamsAfterFailedAssistant() = runTest {
        val vm = viewModel()
        repository.messagesFlow.value = listOf(
            userMessage(1L, "hello?"),
            assistantMessage(2L, "", MessageStatus.FAILED)
        )
        repository.script += ChatEvent.Token("ok")
        repository.script += ChatEvent.Done

        vm.retryLast()

        assertEquals(listOf(2L), repository.retriedFailedIds)
        assertTrue(repository.userMessagesSent.isEmpty())
        assertFalse(vm.state.value.generating)
    }

    @Test
    fun retryLast_ignoredWhenLastMessageIsNotFailedAssistant() = runTest {
        val vm = viewModel()
        repository.messagesFlow.value = listOf(userMessage(1L, "hello"))

        vm.retryLast()

        assertTrue(repository.retriedFailedIds.isEmpty())
        assertFalse(vm.state.value.generating)
    }

    @Test
    fun retryLast_ignoredWhileGenerating() = runTest {
        val vm = viewModel()
        repository.hangAfterScript = true

        vm.onDraftChange("q")
        vm.send()
        vm.retryLast()

        assertEquals(1, repository.sendSettings.size)
        assertTrue(repository.retriedFailedIds.isEmpty())
        vm.stop()
    }

    @Test
    fun messagesAndTitle_areSeededFromRepository() = runTest {
        val vm = viewModel()
        repository.sessionsFlow.value = listOf(ChatSession(7L, "My chat", 1L, 2L))
        repository.messagesFlow.value = listOf(userMessage(1L, "hi"))

        val s = vm.state.value
        assertEquals("My chat", s.sessionTitle)
        assertEquals(1, s.messages.size)
        val part = s.messages.single().parts.single()
        assertTrue(part is ContentPart.Text)
        assertEquals("hi", (part as ContentPart.Text).text)
    }

    @Test
    fun send_usesSettingsFromStore() = runTest {
        val settings = ServerSettings("http://192.168.8.184:8080", "the-model", "key")
        settingsStore.saved = settings
        val vm = viewModel()
        repository.script += ChatEvent.Done

        vm.onDraftChange("q")
        vm.send()

        assertEquals(listOf(settings), repository.sendSettings)
    }

    @Test
    fun send_searchOffByDefault_passesNullEvenWithEndpointConfigured() = runTest {
        val vm = viewModel()
        repository.script += ChatEvent.Done

        vm.onDraftChange("q")
        vm.send()

        // Search is never implicit: per-session permit is off by default.
        assertEquals(listOf<SearchSettings?>(null), repository.sendSearch)
    }

    @Test
    fun send_searchEnabledForSession_passesSearchSettings() = runTest {
        repository.sessionsFlow.value = listOf(
            ChatSession(7L, "My chat", 1L, 2L, searchEnabled = true)
        )
        val vm = viewModel()
        repository.script += ChatEvent.Done

        vm.onDraftChange("q")
        vm.send()

        assertEquals(listOf(settingsStore.savedSearch), repository.sendSearch)
    }

    @Test
    fun retry_searchOffByDefault_passesNull() = runTest {
        val vm = viewModel()
        repository.messagesFlow.value = listOf(
            userMessage(1L, "hello?"),
            assistantMessage(2L, "", MessageStatus.FAILED)
        )
        repository.script += ChatEvent.Done

        vm.retryLast()

        assertEquals(listOf<SearchSettings?>(null), repository.retrySearch)
    }

    @Test
    fun setSearchEnabled_forwardsToRepository() = runTest {
        val vm = viewModel()

        vm.setSearchEnabled(true)
        vm.setSearchEnabled(false)

        assertEquals(listOf(7L to true, 7L to false), repository.searchEnabledCalls)
    }

    @Test
    fun send_whenSettingsCannotBeRead_showsErrorAndKeepsDraft() = runTest {
        settingsStore.loadError = IllegalStateException("Keystore locked")
        val vm = viewModel()

        vm.onDraftChange("keep me")
        vm.send()

        val s = vm.state.value
        assertEquals(false, s.generating)
        assertEquals("keep me", s.draft)
        assertTrue(s.error.orEmpty().startsWith("Could not read settings"))
        assertEquals(0, repository.sendSettings.size)
    }
}
