package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.BuildConfig
import com.wbratley.llmchat.domain.ServerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EncryptedSettingsStoreTest {

    @Test
    fun emptyPrefsFallBackToBuildDefaults() {
        val store = EncryptedSettingsStore(FakeSharedPreferences())

        val settings = store.load()

        assertEquals(BuildConfig.DEFAULT_SERVER_URL, settings.serverUrl)
        assertEquals(BuildConfig.DEFAULT_MODEL, settings.model)
        assertNull(settings.apiKey)
    }

    @Test
    fun savedSettingsSurviveReload() {
        val prefs = FakeSharedPreferences()
        val store = EncryptedSettingsStore(prefs)
        val settings = ServerSettings("http://10.0.0.5:8080", "some-model", "secret")
        store.save(settings)

        // A fresh store instance (simulating an app restart) over the same
        // underlying preferences.
        val reloaded = EncryptedSettingsStore(prefs).load()

        assertEquals("http://10.0.0.5:8080", reloaded.serverUrl)
        assertEquals("some-model", reloaded.model)
        assertEquals("secret", reloaded.apiKey)
    }

    @Test
    fun partialPrefsKeepDefaultsForMissingKeys() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("server_url", "http://192.168.1.10:9999").apply()
        val store = EncryptedSettingsStore(prefs)

        val settings = store.load()

        assertEquals("http://192.168.1.10:9999", settings.serverUrl)
        assertEquals(BuildConfig.DEFAULT_MODEL, settings.model)
        assertNull(settings.apiKey)
    }

    @Test
    fun savingOverwritesAllThreeValues() {
        val prefs = FakeSharedPreferences()
        val store = EncryptedSettingsStore(prefs)
        store.save(ServerSettings("http://a", "m1", "old-key"))
        store.save(ServerSettings("http://b", "m2", null))

        val reloaded = EncryptedSettingsStore(prefs).load()

        assertEquals("http://b", reloaded.serverUrl)
        assertEquals("m2", reloaded.model)
        assertNull(reloaded.apiKey)
    }
}
