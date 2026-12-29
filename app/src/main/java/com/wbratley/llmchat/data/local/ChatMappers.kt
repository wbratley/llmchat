package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.ToolKind
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.serializer

internal val json: Json = Json { ignoreUnknownKeys = true }

/**
 * `List<ContentPart>` with a one-off decode fallback for rows written before
 * the `@SerialName("text")`/`@SerialName("image")` rename: their
 * polymorphic discriminator is the fully-qualified class name, which no
 * longer decodes. The transform rewrites those discriminators; encoding is
 * untouched (fresh rows carry the short names).
 */
private val contentPartList: KSerializer<List<ContentPart>> = object :
    JsonTransformingSerializer<List<ContentPart>>(serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val array = element as? JsonArray ?: return element
        return JsonArray(array.map { rewriteLegacyPartType(it) })
    }
}

private fun rewriteLegacyPartType(part: JsonElement): JsonElement {
    val obj = part as? JsonObject ?: return part
    val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return part
    val shortName = when (type) {
        LEGACY_TEXT_TYPE -> "text"
        LEGACY_IMAGE_TYPE -> "image"
        else -> null
    } ?: return part
    val fields = obj.toMutableMap()
    fields["type"] = JsonPrimitive(shortName)
    return JsonObject(fields)
}

private val resultList: KSerializer<List<SearchResult>> = serializer()

private const val LEGACY_TEXT_TYPE = "com.wbratley.llmchat.domain.ContentPart.Text"
private const val LEGACY_IMAGE_TYPE = "com.wbratley.llmchat.domain.ContentPart.Image"

/**
 * Parts of a row whose partsJson no longer decodes: a visible placeholder
 * keeps the list alive (one bad row must not crash the whole list).
 */
private const val UNREADABLE_PART = "[unreadable message]"

internal fun ChatSession.toEntity(): SessionEntity = SessionEntity(
    id = id,
    title = title,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt,
    searchEnabled = searchEnabled
)

internal fun SessionEntity.fromEntity(): ChatSession = ChatSession(
    id = id,
    title = title,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt,
    searchEnabled = searchEnabled
)

internal fun ChatMessage.toEntity(): MessageEntity = MessageEntity(
    id = id,
    sessionId = sessionId,
    role = role.name,
    partsJson = json.encodeToString(contentPartList, parts),
    reasoning = reasoning,
    createdAt = createdAt,
    status = status.name,
    error = error
)

/**
 * Tolerant by design: every value that cannot be read degrades to a safe
 * default instead of throwing, so one bad row cannot crash the list.
 * Unknown role -> [MessageRole.ASSISTANT] (the row renders as a failed
 * assistant bubble, consistent with the status default, never as a user
 * message the user never sent); unknown status -> [MessageStatus.FAILED]
 * (never fed back to the model as history; the UI offers retry);
 * undecodable parts -> a placeholder part.
 */
internal fun MessageEntity.fromEntity(searchEvents: List<SearchEvent> = emptyList()): ChatMessage {
    val parts = runCatching { json.decodeFromString(contentPartList, partsJson) }
        .getOrNull()
        ?: listOf(ContentPart.Text(UNREADABLE_PART))
    return ChatMessage(
        id = id,
        sessionId = sessionId,
        role = MessageRole.entries.firstOrNull { it.name == role } ?: MessageRole.ASSISTANT,
        parts = parts,
        reasoning = reasoning,
        createdAt = createdAt,
        status = MessageStatus.entries.firstOrNull { it.name == status } ?: MessageStatus.FAILED,
        error = error,
        searchEvents = searchEvents
    )
}

internal fun SearchEvent.toEntity(sessionId: Long, messageId: Long, createdAt: Long): SearchEventEntity =
    SearchEventEntity(
        id = 0,
        sessionId = sessionId,
        messageId = messageId,
        createdAt = createdAt,
        query = query,
        status = status.name,
        kind = kind.name,
        resultsJson = json.encodeToString(resultList, results)
    )

internal fun SearchEventEntity.fromEntity(): SearchEvent {
    val results = if (resultsJson.isBlank()) {
        emptyList()
    } else {
        runCatching { json.decodeFromString(resultList, resultsJson) }.getOrNull() ?: emptyList()
    }
    return SearchEvent(
        query = query,
        status = MessageStatus.entries.firstOrNull { it.name == status } ?: MessageStatus.FAILED,
        results = results,
        kind = ToolKind.entries.firstOrNull { it.name == kind } ?: ToolKind.SEARCH
    )
}
