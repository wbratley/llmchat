package com.wbratley.llmchat.di

import com.wbratley.llmchat.data.remote.NewsBoxClient
import com.wbratley.llmchat.data.remote.OkHttpChatApi
import com.wbratley.llmchat.data.remote.SearxngWebSearcher
import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.NewsFetcher
import com.wbratley.llmchat.domain.WebSearcher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import javax.inject.Named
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

    /**
     * Tool traffic (SearXNG, newsbox) uses a derived client with bounded
     * call and read timeouts: a hung endpoint must fail the tool call
     * instead of leaving the turn in "Searching…"/"Fetching…" until the
     * user presses Stop. The chat client's zero read timeout is only right
     * for SSE.
     */
    @Provides
    @Singleton
    @Named(TOOL_CLIENT)
    fun provideToolClient(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .callTimeout(TOOL_TIMEOUT)
        .readTimeout(TOOL_TIMEOUT)
        .build()

    @Provides
    @Singleton
    fun provideChatApi(client: OkHttpClient): ChatApi = OkHttpChatApi(client)

    /**
     * Web search goes to the SearXNG endpoint only (never arbitrary hosts);
     * the endpoint itself is a setting, read per turn.
     */
    @Provides
    @Singleton
    fun provideWebSearcher(@Named(TOOL_CLIENT) client: OkHttpClient): WebSearcher = SearxngWebSearcher(client)

    /**
     * Spectrum news goes to the newsbox endpoint only (never arbitrary
     * hosts); the endpoint itself is a setting, read per turn.
     */
    @Provides
    @Singleton
    fun provideNewsFetcher(@Named(TOOL_CLIENT) client: OkHttpClient): NewsFetcher = NewsBoxClient(client)
}

const val TOOL_CLIENT = "tool-okhttp-client"
private val TOOL_TIMEOUT: Duration = Duration.ofSeconds(20)
