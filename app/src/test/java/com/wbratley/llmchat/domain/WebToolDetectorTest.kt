package com.wbratley.llmchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebToolDetectorTest {

    private val detector = WebToolDetector()

    private fun outputs(vararg chunks: String): List<WebToolDetector.Output> {
        val out = mutableListOf<WebToolDetector.Output>()
        chunks.forEach { out += detector.accept(it) }
        return out
    }

    private fun textOf(outputs: List<WebToolDetector.Output>) =
        outputs.filterIsInstance<WebToolDetector.Output.Text>().joinToString("") { it.text }

    private fun callOf(outputs: List<WebToolDetector.Output>) =
        outputs.filterIsInstance<WebToolDetector.Output.ToolCall>().singleOrNull()

    @Test
    fun plainTextPassesThroughInOrder() {
        val out = outputs("Hel", "lo ", "world")

        assertEquals("Hello world", textOf(out))
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun searchFenceStraddlingChunksYieldsCall() {
        val out = outputs(
            "A",
            "```sea",
            "rch\n{",
            "\"query\": \"a b\", ",
            "\"max_results\": 2}",
            "\n```",
            "B"
        )

        assertEquals("AB", textOf(out))
        val call = callOf(out)
        assertEquals(ToolKind.SEARCH, call?.kind)
        assertEquals("a b", call?.query)
        assertEquals(2, call?.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun newsFenceStraddlingChunksYieldsCall() {
        val out = outputs(
            "C",
            "```n",
            "ews\n{\n\"topic\": \"bud",
            "get\", \"limit\": 3\n}",
            "\n```",
            "D"
        )

        assertEquals("CD", textOf(out))
        val call = callOf(out)
        assertEquals(ToolKind.NEWS, call?.kind)
        assertEquals("budget", call?.query)
        assertEquals(3, call?.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun fenceBeforeFirstTextYieldsCallAndText() {
        val out = outputs("```search\n", "{\n\"query\": \"q1\"\n}\n```", " Now the answer.")

        assertEquals(" Now the answer.", textOf(out))
        assertEquals("q1", callOf(out)?.query)
        assertEquals(5, callOf(out)?.maxResults) // default
    }

    @Test
    fun newsEmptyTopicIsAValidTopStoriesCall() {
        val out = outputs("```news\n", "{\"topic\": \"\", \"limit\": 4}\n```")

        val call = callOf(out)
        assertEquals(ToolKind.NEWS, call?.kind)
        assertEquals("", call?.query)
        assertEquals(4, call?.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun newsFenceDefaultsLimit() {
        val out = outputs("```news\n", "{\"topic\": \"taxes\"}\n```")

        assertEquals("taxes", callOf(out)?.query)
        assertEquals(5, callOf(out)?.maxResults) // default
    }

    @Test
    fun fenceAtStreamEndIsMalformed() {
        outputs("```search\n", "{\"query\": \"q\"")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun newsFenceAtStreamEndIsMalformed() {
        outputs("```news\n", "{\"topic\": \"q\"")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun invalidJsonInFenceIsMalformed() {
        val out = outputs("```news\nnot json at all\n```", "tail")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
        // The fence content was never shown as text; only the tail is.
        assertEquals("tail", textOf(out))
    }

    @Test
    fun emptyQueryIsMalformed() {
        outputs("```search\n{\"query\": \"  \"}\n```")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun searchFenceWithNewsKeysIsMalformed() {
        // The model used news JSON inside a search fence: not a valid call.
        outputs("```search\n{\"topic\": \"budget\", \"limit\": 3}\n```")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun maxResultsIsClamped() {
        val out = outputs("```search\n{\"query\": \"q\", \"max_results\": 99}\n```")
        assertEquals(10, callOf(out)?.maxResults)

        val out2 = outputs("```search\n{\"query\": \"q\", \"max_results\": 0}\n```")
        assertEquals(1, callOf(out2)?.maxResults)
    }

    @Test
    fun newsLimitIsClamped() {
        val out = outputs("```news\n{\"topic\": \"q\", \"limit\": 99}\n```")
        assertEquals(10, callOf(out)?.maxResults)

        val out2 = outputs("```news\n{\"topic\": \"q\", \"limit\": 0}\n```")
        assertEquals(1, callOf(out2)?.maxResults)
    }

    @Test
    fun oversizedFenceIsMalformed() {
        outputs("```search\n", "x".repeat(70 * 1024))

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun proseMentioningFencesIsLeftAlone() {
        // Fences not at line start (e.g. inline in a sentence) are prose;
        // both kinds must pass through.
        val out = outputs(
            "Use ```search and ```news inline like this, not\n" +
                "```search\n{\"query\": \"real\"}\n```\n" +
                "and\n" +
                "```news\n{\"topic\": \"real\"}\n```."
        )

        val calls = out.filterIsInstance<WebToolDetector.Output.ToolCall>()
        assertEquals(2, calls.size)
        assertEquals("real", calls[0].query)
        assertEquals("real", calls[1].query)
        assertTrue(textOf(out).startsWith("Use ```search and ```news inline"))
    }
}
