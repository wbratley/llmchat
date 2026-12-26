package com.wbratley.llmchat.domain

/** In-memory [SettingsStore] for ViewModel tests. */
class FakeSettingsStore(var saved: ServerSettings = ServerSettings("http://test", "model-a", null)) : SettingsStore {
    override fun load(): ServerSettings = saved

    override fun save(settings: ServerSettings) {
        saved = settings
    }
}
