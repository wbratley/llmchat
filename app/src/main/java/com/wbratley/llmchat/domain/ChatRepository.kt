package com.wbratley.llmchat.domain

import kotlinx.coroutines.flow.Flow

/**
 * Single data source for chat UI: conversations, history, and sending.
 * UI/ViewModels depend on this interface only; implementations live in `data`.
 */
interface ChatRepository {
    /** All conversations, most recently active first. */
    fun sessions(): Flow<List<ChatSession>>

    /** Messages of one conversation, oldest first. Emits on every change. */
    fun messages(sessionId: Long): Flow<List<ChatMessage>>

    /** Creates an empty conversation; returns its id. */
    suspend fun createSession(): Long

    /**
     * Sends [parts] as a user message in [sessionId] and streams the reply.
     *
     * The user message is persisted immediately; the assistant message is
     * persisted when the stream finishes (Done), fails (Error), or is
     * cancelled (partial answer is kept). [model] is the server model id.
     */
    fun send(sessionId: Long, model: String, parts: List<ContentPart>): Flow<ChatEvent>

    /** Deletes a conversation and all of its messages. */
    suspend fun deleteSession(sessionId: Long)
}
