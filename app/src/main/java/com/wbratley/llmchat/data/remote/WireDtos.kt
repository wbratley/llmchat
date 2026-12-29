package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.ToolDefinition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

internal val wireJson: Json = Json {
    ignoreUnknownKeys = true
    // Always emit default values: e.g. stream=true must be explicit on the wire.
    encodeDefaults = true
    // Omit null fields: a text part must not carry "image_url":null (strict
    // servers reject it).
    explicitNulls = false
}

/** OpenAI chat-completions request body (always sent, stream=true). */
@Serializable
data class WireRequest(
    val model: String,
    val messages: List<WireMessage>,
    val stream: Boolean = true,
    /** Native function calling: the tools the model may call (omitted when empty). */
    val tools: List<WireTool>? = null,
    /** `"auto"` whenever [tools] is sent; omitted otherwise. */
    @SerialName("tool_choice") val toolChoice: String? = null
) {
    companion object {
        fun from(request: ChatRequest): WireRequest = WireRequest(
            model = request.model,
            messages = request.messages.map(WireMessage::from),
            tools = request.tools.takeIf { it.isNotEmpty() }?.map(WireTool::from),
            toolChoice = if (request.tools.isEmpty()) null else "auto"
        )
    }
}

/** One function the model may call (OpenAI `tools[]` entry). */
@Serializable
data class WireTool(val type: String = "function", val function: WireFunction) {
    companion object {
        fun from(def: ToolDefinition): WireTool = WireTool(
            function = WireFunction(def.name, def.description, wireJson.parseToJsonElement(def.parametersJson))
        )
    }
}

@Serializable
data class WireFunction(val name: String, val description: String, val parameters: JsonElement)

/** A tool call the model made, echoed back on the assistant turn (OpenAI shape). */
@Serializable
data class WireToolCall(val id: String, val type: String = "function", val function: WireFunctionCall)

@Serializable
data class WireFunctionCall(val name: String, val arguments: String)

@Serializable
data class WireMessage(
    val role: String,
    /** Plain string, array of parts, or null for an assistant turn that only calls tools. */
    val content: JsonElement? = null,
    @SerialName("tool_calls") val toolCalls: List<WireToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null
) {
    companion object {
        /**
         * OpenAI accepts `content` as a plain string or an array of parts.
         * Plain string for text-only messages and always for system/assistant
         * (OpenAI rejects array content on system messages; this app only
         * ever sends text in those roles), array of parts when the message
         * carries images (user role only in practice).
         */
        fun from(message: ChatMessage): WireMessage {
            val text = message.parts.filterIsInstance<ContentPart.Text>().joinToString("") { it.text }
            val hasImage = message.parts.any { it is ContentPart.Image }
            val content: JsonElement? =
                if (message.role == MessageRole.TOOL ||
                    (message.role == MessageRole.ASSISTANT && text.isEmpty() && message.toolCalls.isNotEmpty())
                ) {
                    // OpenAI wants null content on tool results / tool-only turns.
                    if (message.role == MessageRole.TOOL) JsonPrimitive(text) else null
                } else if (message.role == MessageRole.SYSTEM || message.role == MessageRole.ASSISTANT || !hasImage) {
                    JsonPrimitive(text)
                } else {
                    JsonArray(
                        message.parts.map { wireJson.encodeToJsonElement(WirePart.serializer(), WirePart.from(it)) }
                    )
                }
            return WireMessage(
                role = message.role.name.lowercase(),
                content = content,
                toolCalls = message.toolCalls.takeIf { it.isNotEmpty() }
                    ?.map { WireToolCall(it.id, function = WireFunctionCall(it.name, it.argumentsJson)) },
                toolCallId = message.toolCallId
            )
        }
    }
}

@Serializable
data class WirePart(
    val type: String,
    val text: String? = null,
    @SerialName("image_url") val imageUrl: WireImageUrl? = null
) {
    companion object {
        fun from(part: ContentPart): WirePart = when (part) {
            is ContentPart.Text -> WirePart(type = "text", text = part.text)

            is ContentPart.Image -> WirePart(
                type = "image_url",
                imageUrl = WireImageUrl(url = part.dataUrl)
            )
        }
    }
}

@Serializable
data class WireImageUrl(val url: String)

/** One SSE `data:` payload of the chat completions stream. */
@Serializable
data class WireChunk(val choices: List<WireChoice> = emptyList())

@Serializable
data class WireChoice(val delta: WireDelta? = null, @SerialName("finish_reason") val finishReason: String? = null)

@Serializable
data class WireDelta(
    val role: String? = null,
    val content: String? = null,
    @SerialName("reasoning_content") val reasoning: String? = null,
    /** Native tool-call deltas: the first carries id and name, the rest argument fragments. */
    @SerialName("tool_calls") val toolCalls: List<WireToolCallDelta>? = null
)

@Serializable
data class WireToolCallDelta(
    val index: Int = 0,
    val id: String? = null,
    val type: String? = null,
    val function: WireFunctionCallDelta? = null
)

@Serializable
data class WireFunctionCallDelta(val name: String? = null, val arguments: String? = null)

/** Error body of failed requests (`{"error": {...}}`). */
@Serializable
data class WireError(val error: WireErrorBody)

@Serializable
data class WireErrorBody(val message: String? = null, val type: String? = null)

/** `GET /v1/models` response. */
@Serializable
data class WireModels(val data: List<WireModel> = emptyList())

@Serializable
data class WireModel(val id: String)
