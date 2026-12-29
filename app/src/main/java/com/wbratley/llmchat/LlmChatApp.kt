package com.wbratley.llmchat

import android.app.Application
import com.wbratley.llmchat.domain.SettingsStore
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class LlmChatApp : Application() {

    /**
     * Eager: starting the encrypted-prefs build (on the IO dispatcher) at
     * process start instead of when the Settings screen is first opened,
     * so the Keystore work is long done by the time it is needed.
     */
    @Inject
    lateinit var settingsStore: SettingsStore
}
