package com.wbratley.llmchat.domain

/** In-memory [SettingsStore] for ViewModel tests. */
class FakeSettingsStore(
    var saved: ServerSettings = ServerSettings("http://test", "model-a", null),
    var savedSearch: SearchSettings = SearchSettings("http://search", 5, emptyList(), emptyList()),
    /** When set, [load] throws (e.g. a Keystore failure behind the real store). */
    var loadError: Throwable? = null
) : SettingsStore {
    override suspend fun load(): ServerSettings {
        loadError?.let { throw it }
        return saved
    }

    override suspend fun save(settings: ServerSettings) {
        saved = settings
    }

    override suspend fun loadSearch(): SearchSettings = savedSearch

    override suspend fun saveSearch(search: SearchSettings) {
        savedSearch = search
    }
}
