package com.wbratley.llmchat.data.remote

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ServerSettings
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer

/**
 * [ChatApi] over HTTP(S) against an OpenAI-compatible `/v1` server
 * (llama.cpp `llama server` et al.).
 *
 * Cancellation-safe: cancelling the [stream] flow cancels the underlying
 * OkHttp call, which closes the socket. No Android dependencies.
 */
class OkHttpChatApi(private val client: OkHttpClient) : ChatApi {

    override fun stream(settings: ServerSettings, request: ChatRequest): Flow<ChatEvent> = callbackFlow {
        val body = wireJson.encodeToString(
            WireRequest.serializer(),
            WireRequest.from(request)
        )
        val httpRequest = Request.Builder()
            .url("${settings.serverUrl.trimEnd('/')}/v1/chat/completions")
            .header("Content-Type", "application/json")
            .authenticated(settings.apiKey)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val call = client.newCall(httpRequest)
        invokeOnClose { call.cancel() }

        val response = try {
            withContext(Dispatchers.IO) { call.execute() }
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: IOException) {
            send(ChatEvent.Error("Cannot reach server: ${e.message}"))
            close()
            return@callbackFlow
        }

        if (!response.isSuccessful) {
            val detail = withContext(Dispatchers.IO) { readErrorDetail(response) }
            send(ChatEvent.Error("HTTP ${response.code}: $detail"))
            withContext(Dispatchers.IO) { response.close() }
            close()
            return@callbackFlow
        }

        val source = response.body?.source()
        if (source == null) {
            send(ChatEvent.Error("Empty response from server"))
            withContext(Dispatchers.IO) { response.close() }
            close()
            return@callbackFlow
        }

        val parser = SseParser()
        val toolCalls = ToolCallAccumulator()
        try {
            var streamEnded = false
            outer@ while (!streamEnded) {
                val chunk = withContext(Dispatchers.IO) {
                    val buffer = Buffer()
                    if (source.read(buffer, CHUNK_BYTES.toLong()) == -1L) {
                        null
                    } else {
                        buffer.readUtf8()
                    }
                } ?: break
                for (payload in parser.addChunk(chunk)) {
                    streamEnded = !handleData(payload, toolCalls)
                    if (streamEnded) break@outer
                }
            }
            for (payload in parser.flush()) {
                if (!handleData(payload, toolCalls)) {
                    streamEnded = true
                    break
                }
            }
            if (!streamEnded) finishStream(toolCalls) // EOF without [DONE]
        } catch (e: CancellationException) {
            // Stop button / app background: propagate cancellation; caller
            // (repository) persists the partial answer.
            throw e
        } catch (e: IOException) {
            send(ChatEvent.Error("Connection lost: ${e::class.simpleName}: ${e.message}"))
        } finally {
            // Socket I/O must not run on the collector's thread (the main
            // thread, where Android forbids network work). On cancellation the
            // withContext throws immediately and [call.cancel] (invokeOnClose)
            // releases the connection instead.
            if (coroutineContext.isActive) {
                withContext(Dispatchers.IO) { response.close() }
            }
            close()
        }
    }

    override suspend fun fetchModels(settings: ServerSettings): List<String> {
        val httpRequest = Request.Builder()
            .url("${settings.serverUrl.trimEnd('/')}/v1/models")
            .get()
            .authenticated(settings.apiKey)
            .build()
        val call = client.newCall(httpRequest)
        return try {
            val response = withContext(Dispatchers.IO) { call.execute() }
            val text = withContext(Dispatchers.IO) { response.body?.string() }
                ?: throw IOException("Empty response from server")
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}: $text")
            }
            withContext(Dispatchers.IO) {
                wireJson.decodeFromString(WireModels.serializer(), text).data.map { it.id }
            }
        } finally {
            call.cancel()
        }
    }

    /** Adds the `Authorization: Bearer` header when [apiKey] is set. */
    private fun Request.Builder.authenticated(apiKey: String?): Request.Builder =
        apply { if (apiKey != null) header("Authorization", "Bearer $apiKey") }

    /** Ends the stream: any native tool calls first, then exactly one [ChatEvent.Done]. */
    private suspend fun ProducerScope<ChatEvent>.finishStream(toolCalls: ToolCallAccumulator) {
        toolCalls.complete().forEach { send(it) }
        send(ChatEvent.Done)
    }

    /** @return true to keep reading, false to stop the stream. */
    private suspend fun ProducerScope<ChatEvent>.handleData(data: String, toolCalls: ToolCallAccumulator): Boolean {
        if (data == DONE) {
            finishStream(toolCalls)
            return false
        }
        val chunk = try {
            wireJson.decodeFromString(WireChunk.serializer(), data)
        } catch (e: Exception) {
            send(ChatEvent.Error("Malformed server response: ${e.message}"))
            return false
        }
        val choice = chunk.choices.firstOrNull()
        val delta = choice?.delta
        if (delta?.content != null) send(ChatEvent.Token(delta.content))
        if (delta?.reasoning != null) send(ChatEvent.Thinking(delta.reasoning))
        toolCalls.add(delta?.toolCalls)
        return true
    }

    private fun readErrorDetail(response: okhttp3.Response): String {
        val text = try {
            response.body?.string()?.take(MAX_ERROR_CHARS)
        } catch (e: IOException) {
            null
        } ?: return "no details"
        return runCatching {
            wireJson.decodeFromString(WireError.serializer(), text).error.message
        }.getOrNull()?.ifBlank { null } ?: text
    }

    private companion object {
        const val DONE = "[DONE]"
        const val CHUNK_BYTES = 8192
        const val MAX_ERROR_CHARS = 500
    }
}

/**
 * Assembles streamed `tool_calls` deltas into complete calls: the first
 * delta for an index carries the id and function name, later ones append
 * argument fragments (OpenAI streaming shape; llama.cpp emits the same).
 */
internal class ToolCallAccumulator {
    private class Slot(var id: String?, var name: String, val arguments: StringBuilder = StringBuilder())

    private val slots = sortedMapOf<Int, Slot>()

    fun add(deltas: List<WireToolCallDelta>?) {
        deltas?.forEach { d ->
            val slot = slots.getOrPut(d.index) { Slot(null, "") }
            d.id?.let { slot.id = it }
            d.function?.name?.let { slot.name = it }
            slot.arguments.append(d.function?.arguments.orEmpty())
        }
    }

    /** The complete calls, in index order; empty when the model made none. */
    fun complete(): List<ChatEvent.ToolCall> = slots.map { (index, slot) ->
        ChatEvent.ToolCall(slot.id ?: "call_$index", slot.name, slot.arguments.toString())
    }
}
