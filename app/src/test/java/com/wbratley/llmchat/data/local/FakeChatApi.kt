package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRequest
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

    override fun stream(request: ChatRequest): Flow<ChatEvent> = flow {
        requests += request
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }

    override suspend fun fetchModels(): List<String> = emptyList()
}
