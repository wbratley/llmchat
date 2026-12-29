package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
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
    /**
     * `"none"` tells the server not to parse native tool calls (off by
     * default); null (omitted from the wire, `explicitNulls=false`) when the
     * server is expected to parse them itself.
     */
    @SerialName("tool_choice") val toolChoice: String? = null
) {
    companion object {
        fun from(request: ChatRequest, serverToolCalls: Boolean = false): WireRequest = WireRequest(
            model = request.model,
            messages = request.messages.map(WireMessage::from),
            toolChoice = if (serverToolCalls) null else "none"
        )
    }
}

@Serializable
data class WireMessage(val role: String, val content: JsonElement) {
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
            val content: JsonElement =
                if (message.role == MessageRole.SYSTEM || message.role == MessageRole.ASSISTANT || !hasImage) {
                    JsonPrimitive(text)
                } else {
                    JsonArray(
                        message.parts.map { wireJson.encodeToJsonElement(WirePart.serializer(), WirePart.from(it)) }
                    )
                }
            return WireMessage(message.role.name.lowercase(), content)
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
data class WireChoice(val delta: WireDelta? = null)

@Serializable
data class WireDelta(
    val role: String? = null,
    val content: String? = null,
    @SerialName("reasoning_content") val reasoning: String? = null
)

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
