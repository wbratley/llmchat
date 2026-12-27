package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ServerSettings
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Scripted [ChatApi]: [scripts] holds one event list per stream call (the
 * search loop makes several calls per turn); if no script matches the call
 * index, the last script repeats. With [hangAfterScript] the stream stays
 * open after its script (to test cancellation).
 */
class FakeChatApi : ChatApi {
    val scripts = mutableListOf<List<ChatEvent>>()
    var hangAfterScript = false
    val requests = mutableListOf<ChatRequest>()

    override fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent> = flow {
        requests += request
        val script = scripts.getOrElse(requests.size - 1) { scripts.lastOrNull() ?: emptyList() }
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }

    override suspend fun fetchModels(settings: ServerSettings): List<String> = emptyList()
}
