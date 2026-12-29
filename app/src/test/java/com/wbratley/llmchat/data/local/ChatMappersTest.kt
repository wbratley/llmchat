package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.SearchEvent
import com.wbratley.llmchat.domain.SearchResult
import com.wbratley.llmchat.domain.ToolKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun legacyPartsJsonWithFqnDiscriminator_decodes() {
        // The exact shape confirmed on device before the short-name rename:
        // the fully-qualified class name as the "type" discriminator.
        val legacyJson = """[
            {"type":"com.wbratley.llmchat.domain.ContentPart.Text","text":"hi"},
            {"type":"com.wbratley.llmchat.domain.ContentPart.Image","dataUrl":"data:image/jpeg;base64,AAAA","mimeType":"image/jpeg","width":1600,"height":1200}
        ]""".replace("\n", " ")
        val entity = MessageEntity(1, 2, "USER", legacyJson, null, 3, "OK")

        val back = entity.fromEntity()

        assertEquals(listOf<ContentPart>(ContentPart.Text("hi"), image), back.parts)
    }

    @Test
    fun freshRowsUseTheShortDiscriminator() {
        val entity = ChatMessage(
            id = 1,
            sessionId = 2,
            role = MessageRole.USER,
            parts = listOf(ContentPart.Text("hi there"), image),
            reasoning = null,
            createdAt = 3
        ).toEntity()

        assertTrue(entity.partsJson.contains("\"type\":\"text\""))
        assertTrue(entity.partsJson.contains("\"type\":\"image\""))
        assertFalse(entity.partsJson.contains("com.wbratley"))
    }

    @Test
    fun unreadablePartsJsonFallsBackToPlaceholderPart() {
        val entity = MessageEntity(1, 2, "USER", "not-json at all", null, 3, "OK")

        val back = entity.fromEntity()

        assertEquals(listOf<ContentPart>(ContentPart.Text("[unreadable message]")), back.parts)
    }

    @Test
    fun unknownRoleAndStatusUseSafeDefaults() {
        val entity = MessageEntity(1, 2, "SPOOKED", """[{"type":"text","text":"x"}]""", null, 3, "MAYBE")

        val back = entity.fromEntity()

        assertEquals(MessageRole.ASSISTANT, back.role)
        assertEquals(MessageStatus.FAILED, back.status)
    }

    @Test
    fun corruptSearchEventRowUsesSafeDefaults() {
        val event = SearchEventEntity(1, 2, 3, 4, "q", "WEIRD", "BARE", """{nope""")

        val back = event.fromEntity()

        assertEquals(MessageStatus.FAILED, back.status)
        assertEquals(ToolKind.SEARCH, back.kind)
        assertEquals(emptyList<SearchResult>(), back.results)
    }

    @Test
    fun searchEventRow_withResults_decodes() {
        val event =
            SearchEventEntity(
                1,
                2,
                3,
                4,
                "q",
                "OK",
                "NEWS",
                """[{"title":"t","url":"https://a","snippet":null}]"""
            )

        val back = event.fromEntity()

        assertEquals(ToolKind.NEWS, back.kind)
        assertEquals(MessageStatus.OK, back.status)
        assertEquals(1, back.results.size)
    }
}
