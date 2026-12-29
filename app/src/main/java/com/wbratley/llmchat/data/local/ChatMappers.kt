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
import kotlinx.serialization.serializer

internal val json: Json = Json { ignoreUnknownKeys = true }

private val contentPartList: KSerializer<List<ContentPart>> = serializer()
private val resultList: KSerializer<List<SearchResult>> = serializer()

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

internal fun MessageEntity.fromEntity(searchEvents: List<SearchEvent> = emptyList()): ChatMessage = ChatMessage(
    id = id,
    sessionId = sessionId,
    role = MessageRole.valueOf(role),
    parts = json.decodeFromString(contentPartList, partsJson),
    reasoning = reasoning,
    createdAt = createdAt,
    status = MessageStatus.valueOf(status),
    error = error,
    searchEvents = searchEvents
)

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

internal fun SearchEventEntity.fromEntity(): SearchEvent = SearchEvent(
    query = query,
    status = MessageStatus.valueOf(status),
    results = if (resultsJson.isBlank()) {
        emptyList()
    } else {
        json.decodeFromString(resultList, resultsJson)
    },
    kind = ToolKind.valueOf(kind)
)
