package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.NewsGroup
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NewsBoxClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: NewsBoxClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = NewsBoxClient(
            OkHttpClient.Builder().connectTimeout(Duration.ofSeconds(5)).readTimeout(Duration.ofSeconds(5)).build()
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun newsRequestCarriesGroupHoursTopicAndLimit() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body("""{"clusters":[{"articles":[{"outlet":"The Verge AI","lean":"tech","title":"t","url":"u"}]}]}""")
                .build()
        )

        val clusters = client.news(server.url("/").toString(), "Anthropic", 3, group = "tech", hours = 336)

        val target = server.takeRequest().target
        assertEquals("/news", target.substringBefore('?'))
        assertEquals(
            setOf("limit=3", "group=tech", "hours=336", "topic=Anthropic"),
            target.substringAfter('?').split('&').toSet()
        )
        assertEquals(1, clusters.size)
        assertEquals("The Verge AI", clusters.single().articles.single().outlet)
    }

    @Test
    fun hoursIsOmittedWhenNull_andBlankTopicIsOmitted() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"clusters":[]}""").build())

        client.news(server.url("/").toString(), "  ", 5)

        val target = server.takeRequest().target
        assertEquals("/news?limit=5&group=spectrum", target)
    }

    @Test
    fun groupsAreParsedFromTheService() = runTest {
        server.enqueue(
            MockResponse.Builder()
                .body(
                    """{"groups":[{"id":"spectrum","name":"UK political spectrum","description":"Ten UK outlets."},
                        {"id":"tech","name":"Technology","description":"AI and software."}]}"""
                )
                .build()
        )

        val groups = client.groups(server.url("/").toString())

        assertEquals("/groups", server.takeRequest().target)
        assertEquals(
            listOf(
                NewsGroup("spectrum", "UK political spectrum", "Ten UK outlets."),
                NewsGroup("tech", "Technology", "AI and software.")
            ),
            groups
        )
    }

    @Test
    fun httpErrorBecomesIOException() = runTest {
        server.enqueue(MockResponse.Builder().code(400).body("""{"error":"unknown group"}""").build())

        val thrown = runCatching { client.groups(server.url("/").toString()) }.exceptionOrNull()

        assertTrue(thrown is IOException)
        assertEquals("HTTP 400", thrown?.message)
    }
}
