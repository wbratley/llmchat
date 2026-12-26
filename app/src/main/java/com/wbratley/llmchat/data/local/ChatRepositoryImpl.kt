package com.wbratley.llmchat.data.local

import com.wbratley.llmchat.domain.ChatApi
import com.wbratley.llmchat.domain.ChatEvent
import com.wbratley.llmchat.domain.ChatMessage
import com.wbratley.llmchat.domain.ChatRepository
import com.wbratley.llmchat.domain.ChatRequest
import com.wbratley.llmchat.domain.ChatSession
import com.wbratley.llmchat.domain.ContentPart
import com.wbratley.llmchat.domain.MessageRole
import com.wbratley.llmchat.domain.MessageStatus
import com.wbratley.llmchat.domain.ServerSettings
import com.wbratley.llmchat.domain.WallClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map

/**
 * Room-backed chat repository.
 *
 * [send] persists the user message immediately, then streams the reply; the
 * assistant message is persisted once, on Done / Error / cancellation (a
 * cancelled stream keeps its partial answer).
 */
class ChatRepositoryImpl(
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao,
    private val chatApi: ChatApi,
    private val clock: WallClock
) : ChatRepository {

    override fun sessions(): Flow<List<ChatSession>> =
        sessionDao.observeAll().map { list -> list.map { it.fromEntity() } }

    override fun messages(sessionId: Long): Flow<List<ChatMessage>> =
        messageDao.observeAll(sessionId).map { list -> list.map { it.fromEntity() } }

    override suspend fun createSession(): Long = sessionDao.insert(
        SessionEntity(id = 0, title = null, createdAt = clock.nowMs(), lastMessageAt = clock.nowMs())
    )

    override suspend fun deleteSession(sessionId: Long) {
        messageDao.deleteBySession(sessionId)
        sessionDao.delete(sessionId)
    }

    override fun send(sessionId: Long, settings: ServerSettings, parts: List<ContentPart>): Flow<ChatEvent> =
        callbackFlow {
            val now = clock.nowMs()
            val userMessage = ChatMessage(
                id = 0,
                sessionId = sessionId,
                role = MessageRole.USER,
                parts = parts,
                reasoning = null,
                createdAt = now
            )
            messageDao.insert(userMessage.toEntity())
            sessionDao.touch(sessionId, now)
            autoTitleSession(sessionId, parts)

            val history = messageDao.history(sessionId).map { it.fromEntity() }

            val answer = StringBuilder()
            val thinking = StringBuilder()
            var failed = false

            try {
                chatApi.stream(settings, ChatRequest(model = settings.model, messages = history)).collect { event ->
                    when (event) {
                        is ChatEvent.Token -> answer.append(event.text)
                        is ChatEvent.Thinking -> thinking.append(event.text)
                        is ChatEvent.Error -> failed = true
                        is ChatEvent.Done -> Unit
                    }
                    send(event)
                }
            } catch (e: CancellationException) {
                // User pressed Stop (or the app went to background): keep the partial answer.
            }

            // Persist the assistant message when there is something to show:
            // Done -> full answer; Error -> whatever arrived, marked FAILED; cancelled
            // stream -> partial answer (Stop). A failed stream with no content is still
            // persisted so the UI can show a failure bubble with a retry.
            val hadContent = answer.isNotEmpty() || thinking.isNotEmpty()
            if (failed || hadContent) {
                messageDao.insert(
                    ChatMessage(
                        id = 0,
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        parts = if (answer.isNotEmpty()) {
                            listOf(ContentPart.Text(answer.toString()))
                        } else {
                            emptyList()
                        },
                        reasoning = thinking.toString().takeIf { it.isNotEmpty() },
                        createdAt = clock.nowMs(),
                        status = if (failed) MessageStatus.FAILED else MessageStatus.OK
                    ).toEntity()
                )
                sessionDao.touch(sessionId, clock.nowMs())
            }
            close()
        }

    private suspend fun autoTitleSession(sessionId: Long, parts: List<ContentPart>) {
        val raw = parts.filterIsInstance<ContentPart.Text>().firstOrNull()?.text.orEmpty()
        val title = raw.replace('\n', ' ').trim().take(TITLE_LENGTH).trimEnd()
        if (title.isNotEmpty()) {
            sessionDao.setTitleIfBlank(sessionId, title)
        }
    }

    private companion object {
        const val TITLE_LENGTH = 40
    }
}
