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

    // --- native (XML) tool-call format: the model's own, recognised as a safety net ---

    /**
     * Exactly what the model produced on the emulator (messages 34/36/38):
     * the native opener, the bare tool name, the arguments, then a close tag
     * naming the tool. Chunked the way the server delivered it.
     */
    @Test
    fun nativeCallFromDevice_yieldsNewsCallAndNoLeakedText() {
        val out = outputs(
            "${WebToolDetector.NATIVE_OPEN}\n",
            "news\n{\"top",
            "ic\": \"\", \"limit\": 1}\n",
            "</news>"
        )

        assertEquals("", textOf(out))
        val call = callOf(out)
        assertEquals(ToolKind.NEWS, call?.kind)
        assertEquals("", call?.query)
        assertEquals(1, call?.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun nativeCanonicalCall_yieldsSearchCall() {
        val out = outputs(
            "${WebToolDetector.NATIVE_OPEN}\n",
            "{\"name\": \"search\", \"arguments\": {\"query\": \"q\", \"max_results\": 2}}\n",
            "${WebToolDetector.NATIVE_CLOSE}"
        )

        val call = callOf(out)
        assertEquals(ToolKind.SEARCH, call?.kind)
        assertEquals("q", call?.query)
        assertEquals(2, call?.maxResults)
        assertEquals("", textOf(out))
    }

    @Test
    fun nativeCallWithTextAroundIt_yieldsTextThenCall() {
        val out = outputs(
            "Let me look. ${WebToolDetector.NATIVE_OPEN}\n",
            "news\n{\"topic\": \"budget\"}\n</news>"
        )

        assertEquals("Let me look. ", textOf(out))
        assertEquals("budget", callOf(out)?.query)
        assertEquals(5, callOf(out)?.maxResults) // default
    }

    @Test
    fun nativeCallClosedOnSameLine_isRecognised() {
        val out =
            outputs(
                "${WebToolDetector.NATIVE_OPEN}{\"name\": \"news\", \"arguments\": {\"limit\": 3}}${WebToolDetector.NATIVE_CLOSE}"
            )

        val call = callOf(out)
        assertEquals(ToolKind.NEWS, call?.kind)
        assertEquals(3, call?.maxResults)
    }

    @Test
    fun nativeCallUnclosedAtStreamEndIsMalformed() {
        outputs("${WebToolDetector.NATIVE_OPEN}\nnews\n{")
        detector.finish()

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun nativeCallUnknownToolIsMalformed() {
        outputs("${WebToolDetector.NATIVE_OPEN}\nweather\n{\"city\": \"Oslo\"}\n</weather>")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun nativeCallGarbageBodyIsMalformed() {
        outputs("${WebToolDetector.NATIVE_OPEN}\nnot a call\n${WebToolDetector.NATIVE_CLOSE}")

        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun nativeTagInsideFencedBlockIsNotAnOpener() {
        // While a fenced block is open, a native tag in its body is just text.
        val out = outputs(
            "```news\n{\"topic\": \"tags ${WebToolDetector.NATIVE_OPEN}\"}\n```"
        )

        assertEquals("tags ${WebToolDetector.NATIVE_OPEN}", callOf(out)?.query)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    // --- finish(): text held back as a possible opener prefix must be released ---

    @Test
    fun finishReleasesTrailingCodeFence() {
        val out = outputs("Answer:\n```kotlin\nval x = 1\n```")
        val before = textOf(out)

        assertEquals("Answer:\n```kotlin\nval x = 1", before)
        val tail = detector.finish().filterIsInstance<WebToolDetector.Output.Text>().joinToString("") { it.text }
        assertEquals("\n```", tail)
        assertEquals("Answer:\n```kotlin\nval x = 1\n```", before + tail)
        assertEquals(emptyList<WebToolDetector.Output>(), detector.finish()) // idempotent
    }

    @Test
    fun finishReleasesTrailingLtSign() {
        val out = outputs("a <")

        assertEquals("a ", textOf(out))
        assertEquals("<", detector.finish().single().let { (it as WebToolDetector.Output.Text).text })
    }

    @Test
    fun finishInsideOpenFenceReleasesNothing() {
        outputs("```search\n{")

        assertEquals(emptyList<WebToolDetector.Output>(), detector.finish())
        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun nativeTagConstantsAreWellFormed() {
        // Guards the concatenation against well-meant "clean-ups" (issue #1),
        // without spelling the tag out literally in this file.
        assertEquals(11, WebToolDetector.NATIVE_OPEN.length)
        assertTrue(WebToolDetector.NATIVE_OPEN.startsWith("<") && WebToolDetector.NATIVE_OPEN.endsWith(">"))
        assertTrue(WebToolDetector.NATIVE_OPEN.contains("tool_call"))
        assertEquals("</" + WebToolDetector.NATIVE_OPEN.drop(1), WebToolDetector.NATIVE_CLOSE)
    }

    // --- bare JSON: what llama.cpp's tool-call parser leaks when it intercepts the native block ---

    /** The shape the server returned for 3/3 news questions with the app's protocol prompt. */
    @Test
    fun bareJsonWholeReply_yieldsCallAndNoText() {
        val out = outputs("{\"top", "ic\": \"\", \"limit\": 1}")

        assertEquals("", textOf(out))
        val call = callOf(out)
        assertEquals(ToolKind.NEWS, call?.kind)
        assertEquals("", call?.query)
        assertEquals(1, call?.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun bareJsonAfterPreamble_yieldsTextThenCall() {
        val out = outputs("Sure, looking.\n{\"query\": \"x\", \"max_res", "ults\": 2}")

        assertEquals("Sure, looking.\n", textOf(out))
        val call = callOf(out)
        assertEquals(ToolKind.SEARCH, call?.kind)
        assertEquals("x", call?.query)
        assertEquals(2, call?.maxResults)
    }

    @Test
    fun bareCanonicalNameArguments_isCall() {
        val out = outputs("{\"name\": \"news\", \"arguments\": {\"topic\": \"t\", \"limit\": 2}}")

        assertEquals("t", callOf(out)?.query)
        assertEquals(2, callOf(out)?.maxResults)
    }

    @Test
    fun bareJsonWithBracesInsideStrings_closesOnTheRightBrace() {
        val out = outputs("{\"query\": \"a } b { \\\" c\", \"max_results\": 1}")

        assertEquals("a } b { \" c", callOf(out)?.query)
        assertEquals("", textOf(out))
    }

    @Test
    fun bareJsonWithOtherKeys_isJustText() {
        val out = outputs("Example:\n{\"name\": \"Alice\", \"age\": 30}\nDone.")

        assertEquals("Example:\n{\"name\": \"Alice\", \"age\": 30}\nDone.", textOf(out))
        assertEquals(null, callOf(out))
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun bareJsonWithExtraProtocolKey_isJustText() {
        val out = outputs("{\"topic\": \"a\", \"limit\": 3, \"extra\": true}")

        assertEquals("{\"topic\": \"a\", \"limit\": 3, \"extra\": true}", textOf(out))
    }

    @Test
    fun bareJsonUnclosedAtStreamEnd_isReleasedAsText() {
        outputs("{\"topic\": \"b")

        assertEquals("{\"topic\": \"b", detector.finish().single().let { (it as WebToolDetector.Output.Text).text })
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun bareJsonTooLong_isReleasedAsText() {
        val long = "{\"topic\": \"" + "x".repeat(3000)
        val out = outputs(long)

        assertTrue(textOf(out).startsWith("{\"topic\": \"xxxx"))
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    /** Parser swallowed the opening tag only: name line and close tag leak as text, the call still runs. */
    @Test
    fun bareJsonBetweenLeakedTagLines_callStillRuns() {
        val out = outputs("news\n{\"topic\": \"\"}\n</news>")

        assertEquals("", callOf(out)?.query)
        assertEquals("news\n\n</news>", textOf(out))
    }

    // --- finish(): a native block left open by the server's parser is still a call ---

    @Test
    fun nativeBlockUnclosedButParses_isCallAtFinish() {
        outputs("${WebToolDetector.NATIVE_OPEN}\nnews\n{\"topic\": \"\"}")

        val call = detector.finish().filterIsInstance<WebToolDetector.Output.ToolCall>().single()
        assertEquals(ToolKind.NEWS, call.kind)
        assertEquals(5, call.maxResults)
        assertEquals(WebToolDetector.Outcome.Complete, detector.outcome)
    }

    @Test
    fun fencedBlockUnclosedAtFinish_staysMalformed() {
        outputs("```search\n{\"query\": \"q\"")

        assertEquals(emptyList<WebToolDetector.Output>(), detector.finish())
        assertEquals(WebToolDetector.Outcome.Malformed, detector.outcome)
    }

    @Test
    fun nativeNewsCallReadsGroupAndHours() {
        val call = WebToolDetector.nativeCall("news", """{"topic":"AI","group":"tech","hours":336}""")
        assertEquals("tech", call?.group)
        assertEquals(336, call?.hours)

        val odd = WebToolDetector.nativeCall("news", """{"topic":"AI","group":"all groups!","hours":9999}""")
        assertEquals("spectrum", odd?.group) // not a plausible id -> default
        assertEquals(336, odd?.hours) // clamped
        assertEquals(null, WebToolDetector.nativeCall("news", """{"topic":"AI"}""")?.hours)
    }
}
