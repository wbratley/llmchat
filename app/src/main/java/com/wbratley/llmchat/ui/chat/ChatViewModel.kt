package com.wbratley.llmchat.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRepository
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.SettingsStore
import com.wbratley.llmchat.domain.ToolKind
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * UI state for one conversation.
 *
 * [messages] is the persisted history. While [generating], the in-flight
 * assistant reply is shown as a streaming bubble built from
 * [thinking]/[text]/[error]; the repository persists that reply when the
 * stream ends (Done, Error, or Stop), after which the persisted message
 * takes over. [error] survives an errored stream so the failed bubble can
 * show the server's message until the next action.
 */
data class ChatState(
    val sessionTitle: String = "Chat",
    val messages: List<com.wbratley.llmchat.domain.ChatMessage> = emptyList(),
    val draft: String = "",
    val generating: Boolean = false,
    val thinking: String = "",
    val text: String = "",
    val error: String? = null,
    /** Web search enabled for this conversation (off by default). */
    val searchEnabled: Boolean = false,
    /** Web tool calls in flight for the streaming reply (chips under it). */
    val searching: List<InFlightTool> = emptyList()
)

/** A web tool call (search or news) in flight for the streaming reply. */
data class InFlightTool(val kind: ToolKind, val query: String)

@HiltViewModel
class ChatViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: ChatRepository,
    private val settingsStore: SettingsStore
) : ViewModel() {

    private val sessionId: Long = savedStateHandle.get<Long>(SESSION_ID_KEY) ?: 0L

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    private var streamJob: Job? = null

    init {
        viewModelScope.launch {
            repository.messages(sessionId).collect { messages ->
                _state.update { it.copy(messages = messages) }
            }
        }
        viewModelScope.launch {
            repository.sessions()
                .map { sessions -> sessions.firstOrNull { it.id == sessionId } }
                .collect { session ->
                    _state.update {
                        it.copy(
                            sessionTitle = session?.title ?: "Chat",
                            searchEnabled = session?.searchEnabled ?: false
                        )
                    }
                }
        }
    }

    fun onDraftChange(draft: String) {
        _state.update { it.copy(draft = draft) }
    }

    /** Sends the draft as a user message and streams the reply. */
    fun send() {
        val s = _state.value
        val text = s.draft.trim()
        if (text.isEmpty() || s.generating) return
        _state.update { it.copy(draft = "") }
        viewModelScope.launch {
            // Settings are read off the main thread; a failure there (e.g. a
            // Keystore error) must surface, not crash — and the draft is kept.
            runCatching { repository.send(sessionId, settingsStore.load(), search(), listOf(ContentPart.Text(text))) }
                .onSuccess { beginStream(it) }
                .onFailure { e ->
                    _state.update { it.copy(draft = text, error = "Could not read settings: ${e.message}") }
                }
        }
    }

    /** Re-streams the reply after the trailing assistant message failed. */
    fun retryLast() {
        val s = _state.value
        if (s.generating) return
        val failed = s.messages.lastOrNull() ?: return
        if (failed.role != MessageRole.ASSISTANT || failed.status != MessageStatus.FAILED) return
        viewModelScope.launch {
            runCatching { repository.retry(sessionId, settingsStore.load(), search(), failed.id) }
                .onSuccess { beginStream(it) }
                .onFailure { e -> _state.update { it.copy(error = "Could not read settings: ${e.message}") } }
        }
    }

    /**
     * Explicitly enables/disables web search for this conversation
     * (per-session permit; off by default).
     */
    fun setSearchEnabled(enabled: Boolean) {
        viewModelScope.launch { repository.setSearchEnabled(sessionId, enabled) }
    }

    /** Stops the in-flight reply; the partial answer is kept. */
    fun stop() {
        streamJob?.cancel()
    }

    /**
     * The saved search settings when the user explicitly enabled web search
     * for this conversation, otherwise null (off). Search is never implicit:
     * the per-session toggle must be on and an endpoint must be configured.
     */
    private suspend fun search(): SearchSettings? = if (_state.value.searchEnabled) {
        settingsStore.loadSearch().takeIf { it.enabled }
    } else {
        null
    }

    private fun beginStream(flow: Flow<ChatEvent>) {
        _state.update { it.copy(generating = true, thinking = "", text = "", error = null, searching = emptyList()) }
        streamJob = viewModelScope.launch {
            try {
                flow.collect { event ->
                    _state.update { st ->
                        when (event) {
                            is ChatEvent.Token -> st.copy(text = st.text + event.text)

                            is ChatEvent.Thinking -> st.copy(thinking = st.thinking + event.text)

                            is ChatEvent.SearchStarted ->
                                st.copy(searching = st.searching + InFlightTool(event.kind, event.query))

                            is ChatEvent.ToolCall -> st

                            // executed by the repository

                            is ChatEvent.Error -> st.copy(error = event.message)

                            ChatEvent.Done -> st
                        }
                    }
                }
            } catch (e: CancellationException) {
                // Stop: the repository keeps the partial answer; the persisted
                // message takes over. Re-throw only if the whole scope died.
                if (!viewModelScope.isActive) throw e
            } catch (e: Exception) {
                // Unexpected failure (e.g. storage): surface it, stay usable.
                if (viewModelScope.coroutineContext.isActive) {
                    _state.update {
                        it.copy(
                            generating = false,
                            thinking = "",
                            text = "",
                            error = e.message ?: "Something went wrong"
                        )
                    }
                    return@launch
                }
            }
            if (viewModelScope.coroutineContext.isActive) {
                // The error from an errored stream stays put (the failed
                // bubble shows it); the streaming text is owned by the
                // persisted message now.
                _state.update {
                    it.copy(generating = false, thinking = "", text = "", searching = emptyList())
                }
            }
        }
    }

    private companion object {
        const val SESSION_ID_KEY = "sessionId"
    }
}
