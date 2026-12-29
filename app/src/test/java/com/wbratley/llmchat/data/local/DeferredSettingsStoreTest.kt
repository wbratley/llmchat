package com.wbratley.llmchat.data.local

import android.content.SharedPreferences
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DeferredSettingsStoreTest {

    @Test
    fun delegatesToEncryptedSettingsStoreOncePrefsAreBuilt() = runTest {
        val prefs = CompletableDeferred<SharedPreferences>()
        val fakePrefs = FakeSharedPreferences()
        val store = DeferredSettingsStore(prefs)
        prefs.complete(fakePrefs)

        store.save(ServerSettings("http://s:8080", "model", "key"))
        store.saveSearch(
            SearchSettings("http://search", 7, listOf("a.example"), listOf("b.example"), "")
        )

        val loaded = store.load()
        assertEquals("http://s:8080", loaded.serverUrl)
        assertEquals("model", loaded.model)
        assertEquals("key", loaded.apiKey)

        val search = store.loadSearch()
        assertEquals("http://search", search.endpoint)
        assertEquals(7, search.maxResults)
        assertEquals(listOf("a.example"), search.allowedDomains)
        assertEquals(listOf("b.example"), search.blockedDomains)
    }
}
