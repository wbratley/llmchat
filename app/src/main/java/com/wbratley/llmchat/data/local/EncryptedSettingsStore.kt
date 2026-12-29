package com.wbratley.llmchat.data.local

import android.content.SharedPreferences
import com.wbratley.llmchat.BuildConfig
import com.wbratley.llmchat.domain.SearchPolicy
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [SettingsStore] backed by (encrypted) [SharedPreferences].
 *
 * Missing keys fall back to the build defaults (the LAN llama.cpp server and
 * the LAN SearXNG box), so the app works on first launch without
 * configuration. All prefs access runs on the IO dispatcher.
 *
 * Note: `androidx.security:security-crypto` is deprecated with no direct
 * Jetpack replacement. This class plus [DeferredSettingsStore] confine the
 * deprecated API to one place, so a Keystore-based reimplementation only
 * has to replace them.
 */
class EncryptedSettingsStore(private val prefs: SharedPreferences) : SettingsStore {

    override suspend fun load(): ServerSettings = withContext(Dispatchers.IO) {
        ServerSettings(
            serverUrl = prefs.getString(KEY_URL, null) ?: BuildConfig.DEFAULT_SERVER_URL,
            model = prefs.getString(KEY_MODEL, null) ?: BuildConfig.DEFAULT_MODEL,
            apiKey = prefs.getString(KEY_API_KEY, null),
            serverToolCalls = prefs.getBoolean(KEY_SERVER_TOOL_CALLS, false)
        )
    }

    override suspend fun save(settings: ServerSettings) {
        withContext(Dispatchers.IO) {
            prefs.edit()
                .putString(KEY_URL, settings.serverUrl)
                .putString(KEY_MODEL, settings.model)
                .putString(KEY_API_KEY, settings.apiKey)
                .putBoolean(KEY_SERVER_TOOL_CALLS, settings.serverToolCalls)
                .apply()
        }
    }

    override suspend fun loadSearch(): SearchSettings = withContext(Dispatchers.IO) {
        SearchSettings(
            endpoint = prefs.getString(KEY_SEARCH_URL, null) ?: BuildConfig.DEFAULT_SEARCH_URL,
            maxResults = prefs.getInt(KEY_SEARCH_MAX, DEFAULT_SEARCH_MAX),
            allowedDomains = domains(prefs.getString(KEY_SEARCH_ALLOW, null)),
            blockedDomains = domains(prefs.getString(KEY_SEARCH_BLOCK, null)),
            newsEndpoint = prefs.getString(KEY_NEWS_URL, null) ?: BuildConfig.DEFAULT_NEWS_URL
        )
    }

    override suspend fun saveSearch(search: SearchSettings) {
        withContext(Dispatchers.IO) {
            // Normalise on save (lower-case, host only) so the stored lists
            // never depend on how the user typed the entries.
            val allowed = search.allowedDomains.mapNotNull { SearchPolicy.normalizeDomain(it) }
            val blocked = search.blockedDomains.mapNotNull { SearchPolicy.normalizeDomain(it) }
            prefs.edit()
                .putString(KEY_SEARCH_URL, search.endpoint)
                .putInt(KEY_SEARCH_MAX, search.maxResults)
                .putString(KEY_SEARCH_ALLOW, allowed.joinToString(","))
                .putString(KEY_SEARCH_BLOCK, blocked.joinToString(","))
                .putString(KEY_NEWS_URL, search.newsEndpoint)
                .apply()
        }
    }

    private fun domains(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    private companion object {
        const val KEY_URL = "server_url"
        const val KEY_MODEL = "model"
        const val KEY_API_KEY = "api_key"
        const val KEY_SERVER_TOOL_CALLS = "server_tool_calls"
        const val KEY_SEARCH_URL = "search_url"
        const val KEY_SEARCH_MAX = "search_max_results"
        const val KEY_SEARCH_ALLOW = "search_allow_domains"
        const val KEY_SEARCH_BLOCK = "search_block_domains"
        const val KEY_NEWS_URL = "news_url"
        const val DEFAULT_SEARCH_MAX = 5
    }
}
