package com.wbratley.llmchat.di

import com.wbratley.llmchat.data.remote.OkHttpChatApi
import com.wbratley.llmchat.domain.ChatApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(10))
        // Zero read timeout: streaming SSE stays open between tokens while
        // the model thinks; a dead connection is killed by the Stop button.
        .readTimeout(Duration.ZERO)
        .build()

    @Provides
    @Singleton
    fun provideChatApi(client: OkHttpClient): ChatApi = OkHttpChatApi(client)
}
