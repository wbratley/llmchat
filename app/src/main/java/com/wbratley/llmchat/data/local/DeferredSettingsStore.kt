package com.wbratley.llmchat.data.local

import android.content.SharedPreferences
import com.wbratley.llmchat.domain.SearchSettings
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.SettingsStore
import kotlinx.coroutines.CompletableDeferred

/**
 * [SettingsStore] that waits (cooperatively, without blocking the main
 * thread) for its encrypted preferences to be built before the first
 * access. The build (MasterKey + `EncryptedSharedPreferences.create`) runs
 * on the IO dispatcher — see [com.wbratley.llmchat.di.SettingsModule] —
 * because Keystore work can take 100 ms–2 s on first launch.
 */
class DeferredSettingsStore(private val prefs: CompletableDeferred<SharedPreferences>) : SettingsStore {

    override suspend fun load(): ServerSettings = inner().load()

    override suspend fun save(settings: ServerSettings) {
        inner().save(settings)
    }

    override suspend fun loadSearch(): SearchSettings = inner().loadSearch()

    override suspend fun saveSearch(search: SearchSettings) {
        inner().saveSearch(search)
    }

    private suspend fun inner(): SettingsStore = EncryptedSettingsStore(prefs.await())
}
