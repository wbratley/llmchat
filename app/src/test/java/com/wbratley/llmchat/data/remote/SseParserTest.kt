package com.wbratley.llmchat.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class SseParserTest {

    private fun parseAll(vararg chunks: String): List<String> {
        val parser = SseParser()
        val events = mutableListOf<String>()
        chunks.forEach { events += parser.addChunk(it) }
        events += parser.flush()
        return events
    }

    @Test
    fun singleDataLine() {
        assertEquals(listOf("hello"), parseAll("data: hello\n\n"))
    }

    @Test
    fun dataFieldWithoutSpace() {
        assertEquals(listOf("hello"), parseAll("data:hello\n\n"))
    }

    @Test
    fun onlyOneLeadingSpaceIsStripped() {
        assertEquals(listOf("keeps rest"), parseAll("data: keeps rest\n\n"))
    }

    @Test
    fun multipleDataLinesJoinWithNewline() {
        assertEquals(listOf("a\nb"), parseAll("data: a\ndata: b\n\n"))
    }

    @Test
    fun multipleEventsInOneChunk() {
        assertEquals(listOf("a", "b", "c"), parseAll("data: a\n\ndata: b\n\ndata: c\n\n"))
    }

    @Test
    fun eventSplitAcrossChunksMidLine() {
        val parser = SseParser()
        val first = parser.addChunk("data: hel")
        val second = parser.addChunk("lo")
        val third = parser.addChunk("\n\n")
        assertEquals(emptyList<String>(), first)
        assertEquals(emptyList<String>(), second)
        assertEquals(listOf("hello"), third)
    }

    @Test
    fun eventSplitAcrossChunksInFieldName() {
        assertEquals(listOf("x"), parseAll("da", "ta: x\n\n"))
    }

    @Test
    fun crlfLineEndings() {
        assertEquals(listOf("a", "b"), parseAll("data: a\r\n\r\ndata: b\r\n\r\n"))
    }

    @Test
    fun bareCrLineEnding() {
        assertEquals(listOf("a"), parseAll("data: a\r\r\n"))
    }

    @Test
    fun commentLinesAreIgnored() {
        assertEquals(listOf("a"), parseAll(": keep alive\ndata: a\n: another\n\n"))
    }

    @Test
    fun otherFieldsAreIgnored() {
        assertEquals(listOf("a"), parseAll("event: message\ndata: a\nid: 42\nretry: 3000\n\n"))
    }

    @Test
    fun extraBlankLinesAreIgnored() {
        assertEquals(listOf("a", "b"), parseAll("data: a\n\n\n\ndata: b\n\n"))
    }

    @Test
    fun emptyStringPayloads() {
        assertEquals(listOf(""), parseAll("data: \n\n"))
    }

    @Test
    fun lineWithoutColonIsIgnored() {
        assertEquals(listOf("a"), parseAll("garbage\ndata: a\n\n"))
    }

    @Test
    fun chunkBoundaryBetweenDataAndBlankLine() {
        assertEquals(listOf("a"), parseAll("data: a\n", "\n"))
    }

    @Test
    fun chunkBoundaryInsideCrlf() {
        assertEquals(listOf("a"), parseAll("data: a\r", "\n"))
    }

    @Test
    fun unicodeSurvives() {
        assertEquals(listOf("héllo → 世界"), parseAll("data: héllo → 世界\n\n"))
    }

    @Test
    fun flushDispatchesUnterminatedTrailingEvent() {
        val parser = SseParser()
        assertEquals(emptyList<String>(), parser.addChunk("data: tail"))
        assertEquals(listOf("tail"), parser.flush())
    }

    @Test
    fun flushAfterTrailingCr() {
        val parser = SseParser()
        parser.addChunk("data: tail\r")
        assertEquals(listOf("tail"), parser.flush())
    }

    @Test
    fun emptyInputYieldsNothing() {
        val parser = SseParser()
        assertEquals(emptyList<String>(), parser.addChunk(""))
        assertEquals(emptyList<String>(), parser.flush())
    }

    @Test
    fun largePayload() {
        val payload = "x".repeat(100_000)
        val parser = SseParser()
        val chunk = "data: $payload\n\n"
        val half = chunk.length / 2
        val first = parser.addChunk(chunk.substring(0, half))
        val second = parser.addChunk(chunk.substring(half))
        assertEquals(emptyList<String>(), first)
        assertEquals(listOf(payload), second)
    }
}
