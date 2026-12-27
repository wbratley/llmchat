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
     * cancelled (partial answer is kept).
     *
     * [search] enables web search for this turn (null = off, the default).
     */
    fun send(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        parts: List<ContentPart>
    ): Flow<ChatEvent>

    /**
     * Re-streams the assistant reply for the existing conversation history
     * (retry after a failed message).
     *
     * [failedMessageId] must be the id of a FAILED assistant message in
     * [sessionId]; it is removed before the new reply is streamed. No user
     * message is inserted.
     *
     * [search] enables web search for this turn (null = off, the default).
     */
    fun retry(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        failedMessageId: Long
    ): Flow<ChatEvent>

    /**
     * Explicitly enables/disables web search for [sessionId] (per-session
     * permit; off by default).
     */
    suspend fun setSearchEnabled(sessionId: Long, enabled: Boolean)

    /** Deletes a conversation and all of its messages. */
    suspend fun deleteSession(sessionId: Long)
}
