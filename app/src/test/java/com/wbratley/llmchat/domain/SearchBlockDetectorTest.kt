package com.wbratley.llmchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchBlockDetectorTest {

    private fun feed(vararg chunks: String) = SearchBlockDetector().apply {
        chunks.forEach { accept(it) }
    }

    private fun textOf(outputs: List<SearchBlockDetector.Output>) =
        outputs.filterIsInstance<SearchBlockDetector.Output.Text>().joinToString("") { it.text }

    private fun callOf(outputs: List<SearchBlockDetector.Output>) =
        outputs.filterIsInstance<SearchBlockDetector.Output.SearchCall>().singleOrNull()

    @Test
    fun plainTextPassesThroughInOrder() {
        val detector = SearchBlockDetector()
        val out = detector.accept("Hel") + detector.accept("lo ") + detector.accept("world")

        assertEquals("Hello world", textOf(out))
        assertEquals(SearchBlockDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun fenceStraddlingChunksYieldsCall() {
        val detector = SearchBlockDetector()
        val out = detector.accept("A") +
            detector.accept("```sea") +
            detector.accept("rch\n{") +
            detector.accept("\"query\": \"a b\", ") +
            detector.accept("\"max_results\": 2}") +
            detector.accept("\n```") +
            detector.accept("B")

        assertEquals("AB", textOf(out))
        val call = callOf(out)
        assertEquals("a b", call?.query)
        assertEquals(2, call?.maxResults)
        assertEquals(SearchBlockDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun fenceBeforeFirstTextYieldsCallAndText() {
        val detector = SearchBlockDetector()
        val out = detector.accept("```search\n") + detector.accept("{\n\"query\": \"q1\"\n}\n```") +
            detector.accept(" Now the answer.")

        assertEquals(" Now the answer.", textOf(out))
        assertEquals("q1", callOf(out)?.query)
        assertEquals(5, callOf(out)?.maxResults) // default
    }

    @Test
    fun fenceAtStreamEndIsMalformed() {
        val detector = SearchBlockDetector()
        detector.accept("```search\n")
        detector.accept("{\"query\": \"q\"")

        assertEquals(SearchBlockDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun invalidJsonInFenceIsMalformed() {
        val detector = SearchBlockDetector()
        detector.accept("```search\nnot json at all\n```")
        val out = detector.accept("tail")

        assertEquals(SearchBlockDetector.Outcome.Malformed, detector.outcome)
        // The fence content was never shown as text; only the tail is.
        assertEquals("tail", textOf(out))
        assertEquals(null, callOf(out))
    }

    @Test
    fun emptyQueryIsMalformed() {
        val detector = SearchBlockDetector()
        detector.accept("```search\n{\"query\": \"  \"}\n```")

        assertEquals(SearchBlockDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun maxResultsIsClamped() {
        val detector = SearchBlockDetector()
        val out = detector.accept("```search\n{\"query\": \"q\", \"max_results\": 99}\n```")

        assertEquals(10, callOf(out)?.maxResults)

        val detector2 = SearchBlockDetector()
        val out2 = detector2.accept("```search\n{\"query\": \"q\", \"max_results\": 0}\n```")
        assertEquals(1, callOf(out2)?.maxResults)
    }

    @Test
    fun oversizedFenceIsMalformed() {
        val detector = SearchBlockDetector()
        detector.accept("```search\n")
        val big = "x".repeat(70 * 1024)
        detector.accept(big)

        assertEquals(SearchBlockDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun proseMentioningFenceIsLeftAlone() {
        // A fence not at line start (e.g. inline in a sentence) is prose.
        val detector = SearchBlockDetector()
        val out = detector.accept("Use ```search inline like this, not\n```search\n{\"query\": \"real\"}\n```.")

        assertEquals("real", callOf(out)?.query)
        assertTrue(textOf(out).startsWith("Use ```search inline"))
    }
}
