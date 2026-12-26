package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMappersTest {

    private val image = ContentPart.Image(
        dataUrl = "data:image/jpeg;base64,AAAA",
        mimeType = "image/jpeg",
        width = 1600,
        height = 1200
    )

    @Test
    fun session_roundTrips() {
        val session = ChatSession(id = 7, title = "hello", createdAt = 1, lastMessageAt = 2)
        val back = session.toEntity().fromEntity()
        assertEquals(session, back)

        val empty = ChatSession(id = 8, title = null, createdAt = 1, lastMessageAt = 2)
        assertEquals(empty, empty.toEntity().fromEntity())
    }

    @Test
    fun message_textOnly_roundTrips() {
        val message = ChatMessage(
            id = 1,
            sessionId = 2,
            role = MessageRole.USER,
            parts = listOf(ContentPart.Text("hi there")),
            reasoning = null,
            createdAt = 3
        )
        val back = message.toEntity().fromEntity()
        assertEquals(message, back)
    }

    @Test
    fun message_mixedPartsAndReasoning_roundTrips() {
        val message = ChatMessage(
            id = 4,
            sessionId = 5,
            role = MessageRole.ASSISTANT,
            parts = listOf(ContentPart.Text("see:"), image),
            reasoning = "thinking...",
            createdAt = 6,
            status = MessageStatus.FAILED
        )
        val back = message.toEntity().fromEntity()
        assertEquals(message, back)
        assertEquals(MessageStatus.FAILED, back.status)
    }

    @Test
    fun message_emptyParts_roundTrips() {
        val message = ChatMessage(
            id = 9,
            sessionId = 10,
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            reasoning = null,
            createdAt = 11
        )
        assertEquals(message, message.toEntity().fromEntity())
    }
}
