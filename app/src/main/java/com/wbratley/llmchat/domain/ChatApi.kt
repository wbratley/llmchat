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
 * Per-request server connection settings. Kept per-call (not global) so
 * the UI can switch server/model mid-session and tests can vary it.
 */
data class ServerSettings(val serverUrl: String, val model: String, val apiKey: String?)

/**
 * Transport to an OpenAI-compatible chat completions server.
 * Implementations must be cancellation-safe: cancelling the returned [Flow]
 * cancels the in-flight HTTP request.
 */
interface ChatApi {

    /**
     * Streams chat completion events for [request]. Events arrive in
     * order: `Thinking` deltas, then `Token` deltas, then exactly one
     * terminal event ([ChatEvent.Done] or [ChatEvent.Error]).
     *
     * The stream may also complete silently (no terminal event) if
     * collection is cancelled.
     */
    fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent>

    /**
     * Lists model ids available on the server. Throws on HTTP/network
     * errors (the caller shows the message).
     */
    suspend fun fetchModels(settings: ServerSettings): List<String>
}

/** Monotonic-ish wall clock, injectable for tests. */
fun interface WallClock {
    fun nowMs(): Long
}
