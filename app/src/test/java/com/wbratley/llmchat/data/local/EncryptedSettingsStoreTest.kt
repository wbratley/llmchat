package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.BuildConfig
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedSettingsStoreTest {

    @Test
    fun emptyPrefsFallBackToBuildDefaults() = runTest {
        val store = EncryptedSettingsStore(FakeSharedPreferences())

        val settings = store.load()

        assertEquals(BuildConfig.DEFAULT_SERVER_URL, settings.serverUrl)
        assertEquals(BuildConfig.DEFAULT_MODEL, settings.model)
        assertNull(settings.apiKey)
        assertTrue(settings.nativeToolCalls) // on by default
    }

    @Test
    fun savedSettingsSurviveReload() = runTest {
        val prefs = FakeSharedPreferences()
        val store = EncryptedSettingsStore(prefs)
        store.save(ServerSettings("http://10.0.0.5:8080", "some-model", "secret", nativeToolCalls = true))

        // A fresh store instance (simulating an app restart) over the same
        // underlying preferences.
        val reloaded = EncryptedSettingsStore(prefs).load()

        assertEquals("http://10.0.0.5:8080", reloaded.serverUrl)
        assertEquals("some-model", reloaded.model)
        assertEquals("secret", reloaded.apiKey)
        assertTrue(reloaded.nativeToolCalls)

        // Flipping the flag back off must also persist.
        store.save(reloaded.copy(nativeToolCalls = false))
        assertFalse(EncryptedSettingsStore(prefs).load().nativeToolCalls)
    }

    @Test
    fun partialPrefsKeepDefaultsForMissingKeys() = runTest {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("server_url", "http://192.168.1.10:9999").apply()
        val store = EncryptedSettingsStore(prefs)

        val settings = store.load()

        assertEquals("http://192.168.1.10:9999", settings.serverUrl)
        assertEquals(BuildConfig.DEFAULT_MODEL, settings.model)
        assertNull(settings.apiKey)
    }

    @Test
    fun savingOverwritesAllThreeValues() = runTest {
        val prefs = FakeSharedPreferences()
        val store = EncryptedSettingsStore(prefs)
        store.save(ServerSettings("http://a", "m1", "old-key"))
        store.save(ServerSettings("http://b", "m2", null))

        val reloaded = EncryptedSettingsStore(prefs).load()

        assertEquals("http://b", reloaded.serverUrl)
        assertEquals("m2", reloaded.model)
        assertNull(reloaded.apiKey)
    }

    @Test
    fun saveSearchNormalisesDomainLists() = runTest {
        val prefs = FakeSharedPreferences()
        val store = EncryptedSettingsStore(prefs)
        store.saveSearch(
            SearchSettings(
                "http://s",
                5,
                listOf("BBC.co.uk", "https://x.example:8080/news", ""),
                listOf("  ", "http://:8080")
            )
        )

        val reloaded = EncryptedSettingsStore(prefs).loadSearch()

        assertEquals(listOf("bbc.co.uk", "x.example"), reloaded.allowedDomains)
        assertEquals(emptyList<String>(), reloaded.blockedDomains)
    }
}
