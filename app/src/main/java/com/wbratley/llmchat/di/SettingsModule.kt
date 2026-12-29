package com.wbratley.llmchat.di

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.wbratley.llmchat.data.local.DeferredSettingsStore
import com.wbratley.llmchat.domain.SettingsStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {

    /**
     * Builds the MasterKey and the EncryptedSharedPreferences on the IO
     * dispatcher. Keystore work can take 100 ms–2 s on first launch, so it
     * must not run on the main thread; [com.wbratley.llmchat.LlmChatApp]
     * injects the store at process start, so by the time the user can open
     * Settings the prefs are usually already built.
     */
    @Provides
    @Singleton
    fun provideSettingsStore(@ApplicationContext context: Context): SettingsStore {
        val prefs = CompletableDeferred<SharedPreferences>()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            // A Keystore failure (corrupted keys, locked-out Keystore) must
            // surface as an error to the caller, never as a deferred that
            // never completes — that would hang every settings access.
            runCatching {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }.onSuccess(prefs::complete).onFailure(prefs::completeExceptionally)
        }
        return DeferredSettingsStore(prefs)
    }

    private const val PREFS_NAME = "llmchat_settings"
}
