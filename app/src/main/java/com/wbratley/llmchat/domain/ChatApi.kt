package com.wbratley.llmchat.domain

import kotlinx.coroutines.flow.Flow

/** Events emitted while a chat completion is in flight. */
sealed class ChatEvent {
    /** An incremental piece of the assistant answer. */
    data class Token(val text: String) : ChatEvent()

    /**
     * An incremental piece of model reasoning ("thinking") that precedes or
     * accompanies the answer. UI shows this in a collapsible section.
     */
    data class Thinking(val text: String) : ChatEvent()

    /** Stream completed; the assistant message is final. */
    data object Done : ChatEvent()

    /** The request failed; [message] is a human-readable description. */
    data class Error(val message: String) : ChatEvent()
}

/** A request to stream a chat completion. */
data class ChatRequest(val model: String, val messages: List<ChatMessage>)

/**
 * Transport to an OpenAI-compatible chat completions server.
 * Implementations must be cancellation-safe: cancelling the returned [Flow]
 * cancels the in-flight HTTP request.
 */
interface ChatApi {
    fun stream(request: ChatRequest): Flow<ChatEvent>

    /** List model ids on the server (connectivity test). */
    suspend fun fetchModels(): List<String>
}

/** Monotonic-ish wall clock, injectable for tests. */
fun interface WallClock {
    fun nowMs(): Long
}
