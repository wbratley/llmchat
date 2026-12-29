package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.ServerSettings
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OkHttpChatApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: OkHttpChatApi

    private val settings = ServerSettings("http://placeholder", "model-x", null)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .readTimeout(java.time.Duration.ofSeconds(10))
            .build()
        api = OkHttpChatApi(client)
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun realSettings(): ServerSettings = settings.copy(serverUrl = server.url("/").toString().trimEnd('/'))

    private fun chunk(delta: String): String = """{"choices":[{"delta":$delta}]}"""

    private fun streamBody(vararg deltas: String): String =
        deltas.joinToString("") { "data: ${chunk(it)}\n\n" } + "data: [DONE]\n\n"

    private fun request(text: String) = ChatRequest(
        model = "model-x",
        messages = listOf(
            ChatMessage(
                id = 0,
                sessionId = 1,
                role = MessageRole.USER,
                parts = listOf(ContentPart.Text(text)),
                reasoning = null,
                createdAt = 0
            )
        )
    )

    @Test
    fun streamsTokensAndDone() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body(
                    streamBody(
                        """{"role":"assistant","content":null}""",
                        """{"content":"Hel"}""",
                        """{"content":"lo"}"""
                    )
                )
                .build()
        )

        val events = api.stream(realSettings(), request("hi")).toList()

        assertEquals(
            listOf<ChatEvent>(
                ChatEvent.Token("Hel"),
                ChatEvent.Token("lo"),
                ChatEvent.Done
            ),
            events
        )
    }

    @Test
    fun streamsThinkingBeforeTokens() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body(
                    streamBody(
                        """{"reasoning_content":"hmm"}""",
                        """{"reasoning_content":"..."}""",
                        """{"content":"answer"}"""
                    )
                )
                .build()
        )

        val events = api.stream(realSettings(), request("q")).toList()

        assertEquals(
            listOf<ChatEvent>(
                ChatEvent.Thinking("hmm"),
                ChatEvent.Thinking("..."),
                ChatEvent.Token("answer"),
                ChatEvent.Done
            ),
            events
        )
    }

    @Test
    fun httpErrorBecomesErrorEvent() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .code(500)
                .body(
                    """{"error":{"message":"image input is not supported","type":"server_error"}}"""
                )
                .build()
        )

        val events = api.stream(realSettings(), request("x")).toList()

        assertEquals(1, events.size)
        val error = events.single() as ChatEvent.Error
        assertTrue(error.message.contains("500"))
        assertTrue(error.message.contains("image input is not supported"))
    }

    @Test
    fun httpErrorWithoutJsonBodyStillReportsStatus() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("nope").build())

        val events = api.stream(realSettings(), request("x")).toList()

        val error = events.single() as ChatEvent.Error
        assertTrue(error.message.contains("404"))
    }

    @Test
    fun connectionRefusedBecomesErrorEvent() = runTest {
        val dead = realSettings()
        server.close()
        val events = api.stream(dead, request("x")).toList()
        val error = events.single() as ChatEvent.Error
        assertTrue(error.message.contains("Cannot reach server"))
    }

    @Test
    fun requestBodyHasModelMessagesAndStream() = runTest {
        server.enqueue(MockResponse.Builder().body(streamBody("""{"content":"ok"}""")).build())

        api.stream(realSettings(), request("hello there")).toList()

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.target)
        val body = recorded.body!!.utf8()
        assertTrue(body.contains("\"model\":\"model-x\""))
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"role\":\"user\""))
        assertTrue(body.contains("hello there"))
    }

    @Test
    fun imagePartSerializesAsImageUrlDataUrl() = runTest {
        server.enqueue(MockResponse.Builder().body(streamBody("""{"content":"ok"}""")).build())

        val image = ContentPart.Image("data:image/jpeg;base64,AAA", "image/jpeg", 10, 20)
        api.stream(
            realSettings(),
            ChatRequest(
                model = "model-x",
                messages = listOf(
                    ChatMessage(
                        id = 0,
                        sessionId = 1,
                        role = MessageRole.USER,
                        parts = listOf(ContentPart.Text("see"), image),
                        reasoning = null,
                        createdAt = 0
                    )
                )
            )
        ).toList()

        val body = server.takeRequest().body!!.utf8()
        assertTrue(body.contains("\"type\":\"image_url\""))
        assertTrue(body.contains("data:image/jpeg;base64,AAA"))
    }

    @Test
    fun apiKeyIsSentAsBearerHeader() = runTest {
        server.enqueue(MockResponse.Builder().body(streamBody("""{"content":"ok"}""")).build())

        api.stream(
            realSettings().copy(apiKey = "secret-1"),
            request("hi")
        ).toList()

        val recorded = server.takeRequest()
        assertEquals("Bearer secret-1", recorded.headers["Authorization"])
        assertEquals("/v1/chat/completions", recorded.target)
    }

    @Test
    fun noApiKeyMeansNoAuthorizationHeader() = runTest {
        server.enqueue(MockResponse.Builder().body(streamBody("""{"content":"ok"}""")).build())

        api.stream(realSettings(), request("hi")).toList()

        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun cancelInterruptsSlowStream() = runBlocking {
        // One SSE event up front, then only keep-alive comments trickling
        // (chunked, throttled): the stream never terminates on its own.
        // Cancelling must complete cleanly.
        val keepAlive = ": keep-alive\n".repeat(100_000)
        server.enqueue(
            MockResponse.Builder()
                .chunkedBody(
                    """data: {"choices":[{"delta":{"content":"partial"}}]}

""" + keepAlive,
                    1024
                )
                .throttleBody(1024, 1, TimeUnit.MILLISECONDS)
                .build()
        )

        val events = mutableListOf<ChatEvent>()
        var receivedFirst = false
        val job = launch {
            api.stream(realSettings(), request("hi")).collect {
                events += it
                if (events.size == 1) receivedFirst = true
            }
        }

        withTimeout(10_000) {
            while (!receivedFirst) delay(50)
        }
        assertEquals(listOf<ChatEvent>(ChatEvent.Token("partial")), events)

        job.cancel()
        withTimeout(10_000) { job.join() }
        assertEquals(listOf<ChatEvent>(ChatEvent.Token("partial")), events)
    }

    @Test
    fun fetchModelsReturnsIds() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body("""{"data":[{"id":"model-one"},{"id":"model-two"}]}""")
                .build()
        )

        val models = api.fetchModels(realSettings())

        assertEquals(listOf("model-one", "model-two"), models)
        val recorded = server.takeRequest()
        assertEquals("/v1/models", recorded.target)
        assertNull(recorded.headers["Authorization"])
    }

    @Test
    fun fetchModelsSendsAuthorizationHeader() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body("""{"data":[{"id":"model-one"}]}""")
                .build()
        )

        api.fetchModels(realSettings().copy(apiKey = "secret-2"))

        val recorded = server.takeRequest()
        assertEquals("/v1/models", recorded.target)
        assertEquals("Bearer secret-2", recorded.headers["Authorization"])
    }

    @Test
    fun fetchModelsThrowsOnHttpError() = runTest {
        server.enqueue(MockResponse.Builder().code(503).body("unavailable").build())

        val thrown = try {
            api.fetchModels(realSettings())
            null
        } catch (e: Exception) {
            e
        }
        assertTrue(thrown != null)
        assertTrue(thrown!!.message!!.contains("503"))
    }
}
