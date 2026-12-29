package com.wbratley.llmchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchPolicyTest {

    private fun r(url: String) = SearchResult("t", url, "s")

    private val results = listOf(
        r("https://example.com/a"),
        r("https://sub.example.com/b"),
        r("https://allowed.org/c"),
        r("https://blocked.net/d"),
        r("https://sub.blocked.net/e"),
        r("https://other.io/f"),
        r("notaurl")
    )

    @Test
    fun noListsPassesAllValidUrls() {
        val out = SearchPolicy(emptySet(), emptySet()).filter(results)
        // "notaurl" has no http(s) host: dropped (never shown to the model).
        assertEquals(6, out.size)
        assertEquals("https://other.io/f", out.last().url)
    }

    @Test
    fun blockListDropsExactHostAndSubdomains() {
        val out = SearchPolicy(emptySet(), setOf("blocked.net")).filter(results)
        assertEquals(
            listOf(
                "https://example.com/a",
                "https://sub.example.com/b",
                "https://allowed.org/c",
                "https://other.io/f"
            ),
            out.map { it.url }
        )
    }

    @Test
    fun allowListKeepsExactHostAndSubdomains() {
        val out = SearchPolicy(setOf("example.com", "allowed.org"), emptySet()).filter(results)
        assertEquals(
            listOf(
                "https://example.com/a",
                "https://sub.example.com/b",
                "https://allowed.org/c"
            ),
            out.map { it.url }
        )
    }

    @Test
    fun blockWinsOverAllow() {
        val out = SearchPolicy(setOf("example.com"), setOf("sub.example.com")).filter(results)
        assertEquals(listOf("https://example.com/a"), out.map { it.url })
    }

    @Test
    fun suffixMatchIsDotted() {
        // example.com must not match badexample.com (no dot before the suffix).
        val out = SearchPolicy(emptySet(), setOf("example.com")).filter(
            listOf(r("https://badexample.com/x"))
        )
        assertEquals(
            listOf("https://badexample.com/x"),
            out.map { it.url }
        )
    }

    @Test
    fun httpUrlsAreMatchedToo() {
        val out = SearchPolicy(emptySet(), setOf("intranet.lan")).filter(
            listOf(r("http://intranet.lan/wiki"), r("http://public.net/x"))
        )
        assertEquals(listOf("http://public.net/x"), out.map { it.url })
    }

    @Test
    fun configuredListsAreNormalisedOnConstruction() {
        val out = SearchPolicy(
            setOf("Example.Com", "https://sub.example.com:8080/news"),
            setOf("BBC.CO.UK", "https://blocked.net:443/x")
        ).filter(
            listOf(
                r("https://example.com/a"),
                r("https://sub.example.com/b"),
                r("https://bbc.co.uk/c"),
                r("https://sub.bbc.co.uk/d"),
                r("https://blocked.net/e"),
                r("https://other.io/f")
            )
        )
        // Case-insensitive, scheme/port/path stripped; allow-list active so
        // "other.io" is dropped despite being unblocked.
        assertEquals(
            listOf("https://example.com/a", "https://sub.example.com/b"),
            out.map { it.url }
        )
    }

    @Test
    fun blankAndHostlessEntriesAreDropped() {
        val out = SearchPolicy(
            setOf("", "  ", "//", "http://:8080", "/path"),
            setOf("https://:80")
        ).filter(listOf(r("https://a.example/")))
        // The allow-list is empty after normalisation: everything valid passes.
        assertEquals(listOf("https://a.example/"), out.map { it.url })
    }

    @Test
    fun normalizeDomainStripsSchemePathPortAndCase() {
        assertEquals("bbc.co.uk", SearchPolicy.normalizeDomain("https://BBC.co.uk/news"))
        assertEquals("bbc.co.uk", SearchPolicy.normalizeDomain("bbc.co.uk:443"))
        assertEquals("bbc.co.uk", SearchPolicy.normalizeDomain("BBC.co.uk."))
        assertEquals("192.168.8.184", SearchPolicy.normalizeDomain("192.168.8.184"))
        assertNull(SearchPolicy.normalizeDomain(""))
        assertNull(SearchPolicy.normalizeDomain("http://:8080"))
        assertNull(SearchPolicy.normalizeDomain("/path"))
    }
}
