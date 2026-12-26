package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val wireJson: Json = Json {
    ignoreUnknownKeys = true
    // Always emit default values: e.g. stream=true must be explicit on the wire.
    encodeDefaults = true
}

/** OpenAI chat-completions request body (always sent, stream=true). */
@Serializable
data class WireRequest(val model: String, val messages: List<WireMessage>, val stream: Boolean = true) {
    companion object {
        fun from(request: ChatRequest): WireRequest = WireRequest(
            model = request.model,
            messages = request.messages.map(WireMessage::from)
        )
    }
}

@Serializable
data class WireMessage(
    val role: String,
    /** Always an array of parts (valid for text-only too). */
    val content: List<WirePart>
) {
    companion object {
        fun from(message: ChatMessage): WireMessage = WireMessage(
            role = message.role.name.lowercase(),
            content = message.parts.map { WirePart.from(it) }
        )
    }
}

@Serializable
data class WirePart(val type: String, val text: String? = null, val imageUrl: WireImageUrl? = null) {
    companion object {
        fun from(part: ContentPart): WirePart = when (part) {
            is ContentPart.Text -> WirePart(type = "text", text = part.text)

            is ContentPart.Image -> WirePart(
                type = "image_url",
                imageUrl = WireImageUrl(url = part.dataUrl)
            )
        }
    }

    fun toDomain(): ContentPart? = when (type) {
        "text" -> text?.let { ContentPart.Text(it) }

        "image_url" -> imageUrl?.url?.let {
            ContentPart.Image(dataUrl = it, mimeType = "image/unknown", width = 0, height = 0)
        }

        else -> null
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
