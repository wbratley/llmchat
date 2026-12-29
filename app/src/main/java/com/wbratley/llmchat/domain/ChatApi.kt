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

    /**
     * The model asked for a web tool with [query] (in flight). UI shows it
     * in the streaming bubble; the call is logged on the message.
     */
    data class SearchStarted(val query: String, val kind: ToolKind) : ChatEvent()

    /**
     * A complete native tool call the model made (OpenAI function calling),
     * emitted before [Done] when the server reports `finish_reason:
     * "tool_calls"`. The repository executes it and re-invokes the model.
     */
    data class ToolCall(val id: String, val name: String, val argumentsJson: String) : ChatEvent()

    /** The request failed; [message] is a human-readable description. */
    data class Error(val message: String) : ChatEvent()
}

/**
 * A request to stream a chat completion. With [tools] the server is asked to
 * let the model call them natively (OpenAI function calling); empty means the
 * app's text protocol (fenced blocks in the content) is used instead.
 */
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolDefinition> = emptyList()
)

/**
 * Transport to an OpenAI-compatible chat completions server.
 * Implementations must be cancellation-safe: cancelling the returned [Flow]
 * cancels the in-flight HTTP request.
 */
interface ChatApi {

    /**
     * Streams chat completion events for [request]. Events arrive in
     * order: `Thinking` deltas, then `Token` deltas, then exactly one
     * terminal event — [ChatEvent.Done] on success or [ChatEvent.Error]
     * on failure — after which the flow completes.
     *
     * Callers treat flow completion, not the terminal event, as the
     * end-of-stream signal: both terminal outcomes end the flow, and an
     * errored stream completes after its [ChatEvent.Error] (no
     * [ChatEvent.Done] follows).
     *
     * The stream may also complete without a terminal event if collection
     * is cancelled.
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
