package com.wbratley.llmchat.domain

/** Persistence for [ServerSettings]. */
interface SettingsStore {
    fun load(): ServerSettings

    fun save(settings: ServerSettings)
}
