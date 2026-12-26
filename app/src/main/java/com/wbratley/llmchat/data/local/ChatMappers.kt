package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

internal val json: Json = Json { ignoreUnknownKeys = true }

private val contentPartList: KSerializer<List<ContentPart>> = serializer()

internal fun ChatSession.toEntity(): SessionEntity = SessionEntity(
    id = id,
    title = title,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt
)

internal fun SessionEntity.fromEntity(): ChatSession = ChatSession(
    id = id,
    title = title,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt
)

internal fun ChatMessage.toEntity(): MessageEntity = MessageEntity(
    id = id,
    sessionId = sessionId,
    role = role.name,
    partsJson = json.encodeToString(contentPartList, parts),
    reasoning = reasoning,
    createdAt = createdAt,
    status = status.name
)

internal fun MessageEntity.fromEntity(): ChatMessage = ChatMessage(
    id = id,
    sessionId = sessionId,
    role = MessageRole.valueOf(role),
    parts = json.decodeFromString(contentPartList, partsJson),
    reasoning = reasoning,
    createdAt = createdAt,
    status = MessageStatus.valueOf(status)
)
