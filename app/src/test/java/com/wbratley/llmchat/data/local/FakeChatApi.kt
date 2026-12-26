package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Scripted [ChatApi]: emits [script] in order; if [hangAfterScript] is set,
 * the stream stays open after the script (to test cancellation).
 */
class FakeChatApi : ChatApi {
    val script = mutableListOf<ChatEvent>()
    var hangAfterScript = false
    val requests = mutableListOf<ChatRequest>()
    var lastSettings: ServerSettings? = null

    override fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent> = flow {
        lastSettings = settings
        requests += request
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }

    override suspend fun fetchModels(settings: ServerSettings): List<String> = emptyList()
}
