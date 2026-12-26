package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Opt-in tests against a real llama.cpp server. Skipped unless the
 * LLMCHAT_TEST_SERVER environment variable points at the server root, e.g.
 *
 *   LLMCHAT_TEST_SERVER=http://192.168.8.184:8080 ./gradlew test
 */
class OkHttpChatApiLiveTest {

    private val serverUrl = System.getenv("LLMCHAT_TEST_SERVER")
    private lateinit var api: OkHttpChatApi

    @Before
    fun assumeServer() {
        assumeTrue(serverUrl != null)
        val client = OkHttpClient.Builder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .readTimeout(java.time.Duration.ofMinutes(5))
            .build()
        api = OkHttpChatApi(client)
    }

    private fun settings(model: String) = ServerSettings(serverUrl!!.trimEnd('/'), model, null)

    @Test
    fun fetchModelsAgainstLiveServer() = runBlocking {
        val models = api.fetchModels(settings("ignored"))
        org.junit.Assert.assertTrue(models.isNotEmpty())
        val model = models.first()
        // And actually stream a token from it.
        val request = ChatRequest(
            model = model,
            messages = listOf(
                ChatMessage(
                    id = 0,
                    sessionId = 1,
                    role = MessageRole.USER,
                    parts = listOf(ContentPart.Text("Say exactly: ok")),
                    reasoning = null,
                    createdAt = 0
                )
            )
        )
        val events = api.stream(settings(model), request).toList()
        val tokens = events.filterIsInstance<ChatEvent.Token>().joinToString("")
        org.junit.Assert.assertTrue(tokens.isNotEmpty())
        org.junit.Assert.assertTrue(events.last() is ChatEvent.Done || events.last() is ChatEvent.Error)
    }
}
