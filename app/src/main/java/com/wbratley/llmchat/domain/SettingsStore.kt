package com.wbratley.llmchat.domain

/** Persistence for [ServerSettings] and [SearchSettings]. */
interface SettingsStore {
    fun load(): ServerSettings

    fun save(settings: ServerSettings)

    fun loadSearch(): SearchSettings

    fun saveSearch(search: SearchSettings)
}
