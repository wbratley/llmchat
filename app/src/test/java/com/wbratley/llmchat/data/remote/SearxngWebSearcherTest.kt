package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.SearchResult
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

class SearxngWebSearcherTest {

    private lateinit var server: MockWebServer
    private lateinit var searcher: SearxngWebSearcher

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(5))
            .build()
        searcher = SearxngWebSearcher(client)
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun parsesResultsAndCapsAtMaxResults() = runTest {
        server.enqueue(
            MockResponse.Builder().body(
                """
                {
                  "results": [
                    {"title": "A", "url": "https://a.example/1", "content": "snippet a"},
                    {"title": "B", "url": "https://b.example/2", "content": null},
                    {"title": "C", "url": "https://c.example/3", "content": "snippet c"},
                    {"title": "D", "url": "https://d.example/4", "content": "snippet d"}
                  ]
                }
                """.trimIndent()
            ).build()
        )

        val results = searcher.search(server.url("/").toString(), "solar power", 2)

        assertEquals(2, results.size)
        assertEquals("A", results[0].title)
        assertEquals("https://a.example/1", results[0].url)
        assertEquals("snippet a", results[0].snippet)
        assertEquals(null, results[1].snippet)

        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/search?format=json&q=solar+power", recorded.target)
    }

    @Test
    fun urlEncodesTheQuery() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"results": []}""").build())

        searcher.search(server.url("/").toString(), "a b & c", 5)

        val recorded = server.takeRequest()
        assertTrue(recorded.target!!.startsWith("/search?format=json&q=a+b+%26+c"))
    }

    @Test
    fun httpErrorThrows() = runTest {
        server.enqueue(MockResponse.Builder().code(500).body("{}").build())

        val e = runCatching {
            searcher.search(server.url("/").toString(), "q", 5)
        }.exceptionOrNull()

        assertTrue(e is java.io.IOException)
        assertTrue(e!!.message!!.contains("500"))
    }

    @Test
    fun emptyResultsParseToEmptyList() = runTest {
        server.enqueue(MockResponse.Builder().body("""{"results": []}""").build())

        assertEquals(emptyList<SearchResult>(), searcher.search(server.url("/").toString(), "q", 5))
    }
}
