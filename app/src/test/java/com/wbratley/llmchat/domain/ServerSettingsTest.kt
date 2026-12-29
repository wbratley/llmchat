package com.wbratley.llmchat.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerSettingsTest {

    @Test
    fun trimsWhitespace() {
        assertEquals("http://a:1", ServerSettings.normalizeUrl("  http://a:1  "))
    }

    @Test
    fun addsHttpSchemeWhenMissing() {
        assertEquals("http://192.168.8.184:8080", ServerSettings.normalizeUrl("192.168.8.184:8080"))
    }

    @Test
    fun preservesExplicitHttps() {
        assertEquals("https://example.com", ServerSettings.normalizeUrl("https://example.com"))
    }

    @Test
    fun stripsTrailingSlash() {
        assertEquals("http://a:1", ServerSettings.normalizeUrl("http://a:1/"))
        assertEquals("http://a:1", ServerSettings.normalizeUrl("http://a:1///"))
    }

    @Test
    fun rejectsEmptyInput() {
        assertNull(ServerSettings.normalizeUrl(""))
        assertNull(ServerSettings.normalizeUrl("   "))
    }

    @Test
    fun rejectsMissingHost() {
        assertNull(ServerSettings.normalizeUrl("http://"))
        assertNull(ServerSettings.normalizeUrl("https://"))
    }

    @Test
    fun rejectsPortWithoutHost() {
        assertNull(ServerSettings.normalizeUrl("http://:8080"))
        assertNull(ServerSettings.normalizeUrl(":8080"))
        assertNull(ServerSettings.normalizeUrl(":8080/"))
    }

    @Test
    fun keepsPathAndPort() {
        assertEquals("http://a:8080/v1", ServerSettings.normalizeUrl("http://a:8080/v1"))
    }
}
