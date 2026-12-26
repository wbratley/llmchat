package com.wbratley.llmchat.data.local

import android.content.SharedPreferences
import com.wbratley.llmchat.BuildConfig
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.SettingsStore

/**
 * [SettingsStore] backed by (encrypted) [SharedPreferences].
 *
 * Missing keys fall back to the build defaults (the LAN llama.cpp server),
 * so the app works on first launch without configuration.
 */
class EncryptedSettingsStore(private val prefs: SharedPreferences) : SettingsStore {

    override fun load(): ServerSettings = ServerSettings(
        serverUrl = prefs.getString(KEY_URL, null) ?: BuildConfig.DEFAULT_SERVER_URL,
        model = prefs.getString(KEY_MODEL, null) ?: BuildConfig.DEFAULT_MODEL,
        apiKey = prefs.getString(KEY_API_KEY, null)
    )

    override fun save(settings: ServerSettings) {
        prefs.edit()
            .putString(KEY_URL, settings.serverUrl)
            .putString(KEY_MODEL, settings.model)
            .putString(KEY_API_KEY, settings.apiKey)
            .apply()
    }

    private companion object {
        const val KEY_URL = "server_url"
        const val KEY_MODEL = "model"
        const val KEY_API_KEY = "api_key"
    }
}
