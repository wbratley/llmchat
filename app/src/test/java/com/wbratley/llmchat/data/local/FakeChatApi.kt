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

    /** When set, a request carrying `tools` fails with this error (server without tool support). */
    var rejectTools: String? = null
    val requests = mutableListOf<ChatRequest>()
    private var served = 0

    override fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent> = flow {
        requests += request
        if (rejectTools != null && request.tools.isNotEmpty()) {
            // Rejected before any script is consumed: the caller's retry gets the next one.
            emit(ChatEvent.Error(rejectTools!!))
            return@flow
        }
        val script = scripts.getOrElse(served++) { scripts.lastOrNull() ?: emptyList() }
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }

    override suspend fun fetchModels(settings: ServerSettings): List<String> = emptyList()
}
