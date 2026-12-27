package com.wbratley.llmchat.domain

/** In-memory [SettingsStore] for ViewModel tests. */
class FakeSettingsStore(
    var saved: ServerSettings = ServerSettings("http://test", "model-a", null),
    var savedSearch: SearchSettings = SearchSettings("http://search", 5, emptyList(), emptyList())
) : SettingsStore {
    override fun load(): ServerSettings = saved

    override fun save(settings: ServerSettings) {
        saved = settings
    }

    override fun loadSearch(): SearchSettings = savedSearch

    override fun saveSearch(search: SearchSettings) {
        savedSearch = search
    }
}
