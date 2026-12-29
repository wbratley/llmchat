package com.wbratley.llmchat.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Roles for a single message in a chat. */
enum class MessageRole {
    USER,
    ASSISTANT,
    SYSTEM
}

/** Whether the message was delivered successfully by the server. */
enum class MessageStatus {
    OK,
    FAILED
}

/**
 * One piece of message content, in order.
 * Mirrors the OpenAI wire shape: [ContentPart.Text] is a text segment,
 * [ContentPart.Image] is an inline image (data URL), which works against any
 * vision-capable server; text-only servers reject image parts, and the client
 * surfaces that error.
 */
@Serializable
sealed class ContentPart {
    /**
     * Short discriminators ("text"/"image") instead of the fully-qualified
     * class names, so a package or class rename does not make every stored
     * message undecodable. Rows written before the rename still carry the
     * FQN; the local mappers rewrite them on decode.
     */
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : ContentPart()

    @Serializable
    @SerialName("image")
    data class Image(
        /** `data:` URL (base64), e.g. `data:image/jpeg;base64,...`. */
        val dataUrl: String,
        val mimeType: String,
        val width: Int,
        val height: Int
    ) : ContentPart()
}

/** A single message in a [ChatSession]. [id] is 0 until persisted. */
data class ChatMessage(
    val id: Long,
    val sessionId: Long,
    val role: MessageRole,
    val parts: List<ContentPart>,
    /** Model reasoning/thinking text, if the server streamed one. */
    val reasoning: String?,
    val createdAt: Long,
    val status: MessageStatus = MessageStatus.OK,
    /** Why the message failed, when [status] is [MessageStatus.FAILED]. */
    val error: String? = null,
    /** Web searches the model issued for this message (assistant only). */
    val searchEvents: List<SearchEvent> = emptyList()
)

/** A conversation between the user and the model. */
data class ChatSession(
    val id: Long,
    /** Null/empty until the first user message titles it. */
    val title: String?,
    val createdAt: Long,
    val lastMessageAt: Long,
    /**
     * Web search explicitly enabled for this conversation (off by default;
     * the chat screen toggles it with a confirm dialog).
     */
    val searchEnabled: Boolean = false
)
