package com.wbratley.llmchat.domain

/**
 * Persistence for [ServerSettings] and [SearchSettings].
 *
 * All operations are suspend: the production store is backed by
 * EncryptedSharedPreferences, and both the Keystore-backed build and the
 * prefs I/O must happen off the main thread.
 */
interface SettingsStore {
    suspend fun load(): ServerSettings

    suspend fun save(settings: ServerSettings)

    suspend fun loadSearch(): SearchSettings

    suspend fun saveSearch(search: SearchSettings)
}
