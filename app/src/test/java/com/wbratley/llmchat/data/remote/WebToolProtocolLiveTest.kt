package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.data.local.ChatRepositoryImpl
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.ToolCallRecord
import com.wbratley.llmchat.domain.WebToolDetector
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Opt-in end-to-end check of the text tool protocol against a real
 * llama.cpp server: the app's exact system prompt goes through the real
 * [OkHttpChatApi] into the real [WebToolDetector], and a tool call must come
 * out — whichever shape the model (and the server's tool-call parser) produce.
 * Skipped unless LLMCHAT_TEST_SERVER is set, e.g.
 *
 *   LLMCHAT_TEST_SERVER=http://127.0.0.1:8080 ./gradlew testDebugUnitTest --tests '*LiveTest*'
 */
class WebToolProtocolLiveTest {

    private val serverUrl = System.getenv("LLMCHAT_TEST_SERVER")
    private lateinit var api: OkHttpChatApi

    @Before
    fun assumeServer() {
        assumeTrue(serverUrl != null)
        api = OkHttpChatApi(
            OkHttpClient.Builder()
                .connectTimeout(java.time.Duration.ofSeconds(10))
                .readTimeout(java.time.Duration.ofMinutes(5))
                .build()
        )
    }

    private val settings = ServerSettings(serverUrl?.trimEnd('/').orEmpty(), "", null)
    private val search = SearchSettings("http://searxng", 5, emptyList(), emptyList(), "http://newsbox")

    private suspend fun toolCallFor(
        question: String,
        followUp: List<ChatMessage> = emptyList(),
        native: Boolean = true
    ): Pair<WebToolDetector.Output.ToolCall?, WebToolDetector.Outcome> {
        val request = ChatRequest(
            model = api.fetchModels(settings).first(),
            tools = if (native) ChatRepositoryImpl.toolDefinitions(search) else emptyList(),
            messages = listOf(
                ChatMessage(
                    0,
                    0,
                    MessageRole.SYSTEM,
                    listOf(ContentPart.Text(ChatRepositoryImpl.webPrompt(search))),
                    null,
                    0
                ),
                ChatMessage(0, 0, MessageRole.USER, listOf(ContentPart.Text(question)), null, 0)
            ) + followUp
        )
        val detector = WebToolDetector()
        val outputs = mutableListOf<WebToolDetector.Output>()
        val events = api.stream(settings, request).toList()
        lastContent = events.filterIsInstance<ChatEvent.Token>().joinToString("") { it.text }
        events.filterIsInstance<ChatEvent.ToolCall>().forEach {
            outputs +=
                WebToolDetector.nativeCall(it.name, it.argumentsJson) ?: return@forEach
        }
        events.forEach { event -> if (event is ChatEvent.Token) outputs += detector.accept(event.text) }
        outputs += detector.finish()
        return outputs.filterIsInstance<WebToolDetector.Output.ToolCall>().lastOrNull() to detector.outcome
    }

    @Test
    fun newsQuestion_yieldsANewsToolCall() = runBlocking {
        val (call, outcome) = toolCallFor("What is the top story across the UK political spectrum today?")
        assertEquals(WebToolDetector.Outcome.Complete, outcome)
        assertEquals(com.wbratley.llmchat.domain.ToolKind.NEWS, call?.kind)
    }

    @Test
    fun budgetQuestion_yieldsANewsToolCall() = runBlocking {
        val (call, outcome) = toolCallFor("What's the latest on the budget?")
        assertEquals(WebToolDetector.Outcome.Complete, outcome)
        assertEquals(com.wbratley.llmchat.domain.ToolKind.NEWS, call?.kind)
        assertTrue(call?.query.orEmpty().contains("budget"))
    }

    @Test
    fun factQuestion_yieldsASearchToolCall() = runBlocking {
        val (call, outcome) = toolCallFor("What's the current population of Reykjavik?")
        assertEquals(WebToolDetector.Outcome.Complete, outcome)
        assertEquals(com.wbratley.llmchat.domain.ToolKind.SEARCH, call?.kind)
    }

    /**
     * The shape that broke on the phone: after a news result is already in
     * the conversation, the model used to revert to its native format and the
     * server swallowed the block, leaving a dangling "Let me pull more
     * coverage…" with no call and no answer. Native calling must yield either
     * a real call or a real answer — never a short preamble alone.
     */
    @Test
    fun followUpAfterNewsResult_yieldsACallOrARealAnswer_neverADanglingPreamble() = runBlocking {
        fun text(t: String) = listOf(ContentPart.Text(t))
        val history = listOf(
            ChatMessage(0, 0, MessageRole.USER, text("What's the latest on the social media ban in the UK?"), null, 0),
            ChatMessage(
                0,
                0,
                MessageRole.ASSISTANT,
                emptyList(),
                null,
                0,
                toolCalls = listOf(ToolCallRecord("c1", "news", "{\"topic\":\"social media ban\",\"limit\":5}"))
            ),
            ChatMessage(
                0,
                0,
                MessageRole.TOOL,
                text(
                    "Story 1:\n- The Guardian [Left]: Ministers defend online safety rules — https://theguardian.com/a\n- Daily Mail [Right]: Ban for under-16s \"unworkable\" — https://dailymail.co.uk/b"
                ),
                null,
                0,
                toolCallId = "c1"
            ),
            ChatMessage(
                0,
                0,
                MessageRole.ASSISTANT,
                text("The Guardian says ministers defended the rules; the Mail calls a ban unworkable."),
                null,
                0
            ),
            ChatMessage(0, 0, MessageRole.USER, text("what do the right wing papers say about it"), null, 0)
        )
        val (call, outcome) = toolCallFor("ignored", followUp = history)

        assertEquals(WebToolDetector.Outcome.Complete, outcome)
        val answer = lastContent
        assertTrue(
            "dangling reply: call=$call content=${answer.take(80)}",
            call != null || answer.length > 150
        )
    }

    private var lastContent = ""
}
