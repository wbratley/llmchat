package com.wbratley.llmchat.ui.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbratley.llmchat.domain.ChatRepository
import com.wbratley.llmchat.domain.ChatSession
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ConversationsViewModel
@Inject
constructor(private val repository: ChatRepository) : ViewModel() {

    val sessions: StateFlow<List<ChatSession>> = repository.sessions()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Creates an empty conversation and reports its id on the main thread. */
    fun createNewChat(onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            onCreated(repository.createSession())
        }
    }

    /** Deletes a conversation and its messages. */
    fun delete(sessionId: Long) {
        viewModelScope.launch {
            repository.deleteSession(sessionId)
        }
    }
}
