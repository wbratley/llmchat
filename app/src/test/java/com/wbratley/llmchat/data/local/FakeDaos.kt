package com.wbratley.llmchat.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * In-memory [SessionDao] for JVM tests.
 *
 * Like Room, write operations throw [CancellationException] when the calling
 * coroutine is already cancelled. (A plain mock answers regardless of
 * cancellation, which would mask cancel-unsafe finalization in the
 * repository under test.)
 */
class FakeSessionDao : SessionDao {
    val sessions = mutableListOf<SessionEntity>()
    private var nextId = 1L

    override fun observeAll(): Flow<List<SessionEntity>> = flowOf(sessions.toList())

    override suspend fun insert(session: SessionEntity): Long {
        checkNotCancelled()
        val id = nextId++
        sessions += session.copy(id = id)
        return id
    }

    override suspend fun touch(id: Long, lastMessageAt: Long) {
        checkNotCancelled()
        val i = sessions.indexOfFirst { it.id == id }
        if (i >= 0) {
            sessions[i] = sessions[i].copy(lastMessageAt = lastMessageAt)
        }
    }

    override suspend fun setTitleIfBlank(id: Long, title: String) {
        checkNotCancelled()
        val i = sessions.indexOfFirst { it.id == id }
        if (i >= 0 && sessions[i].title.isNullOrEmpty()) {
            sessions[i] = sessions[i].copy(title = title)
        }
    }

    override suspend fun setSearchEnabled(id: Long, enabled: Boolean) {
        checkNotCancelled()
        val i = sessions.indexOfFirst { it.id == id }
        if (i >= 0) {
            sessions[i] = sessions[i].copy(searchEnabled = enabled)
        }
    }

    override suspend fun delete(id: Long) {
        checkNotCancelled()
        sessions.removeAll { it.id == id }
    }
}

/** In-memory [SearchEventDao] for JVM tests. */
class FakeSearchEventDao : SearchEventDao {
    val events = mutableListOf<SearchEventEntity>()
    private var nextId = 1L

    override suspend fun insert(event: SearchEventEntity): Long {
        checkNotCancelled()
        val id = nextId++
        events += event.copy(id = id)
        return id
    }

    override fun observeBySession(sessionId: Long): Flow<List<SearchEventEntity>> =
        flowOf(events.filter { it.sessionId == sessionId }.toList())

    override suspend fun deleteBySession(sessionId: Long) {
        checkNotCancelled()
        events.removeAll { it.sessionId == sessionId }
    }

    override suspend fun deleteByMessage(messageId: Long) {
        checkNotCancelled()
        events.removeAll { it.messageId == messageId }
    }
}

/** In-memory [MessageDao] for JVM tests, with the same cancellation behavior as [FakeSessionDao]. */
class FakeMessageDao : MessageDao {
    val inserted = mutableListOf<MessageEntity>()
    private var nextId = 1L

    override fun observeAll(sessionId: Long): Flow<List<MessageEntity>> =
        flowOf(inserted.filter { it.sessionId == sessionId }.toList())

    override suspend fun history(sessionId: Long): List<MessageEntity> = inserted.filter { it.sessionId == sessionId }

    override suspend fun insert(message: MessageEntity): Long {
        checkNotCancelled()
        val id = nextId++
        inserted += message.copy(id = id)
        return id
    }

    override suspend fun deleteById(id: Long) {
        checkNotCancelled()
        inserted.removeAll { it.id == id }
    }

    override suspend fun deleteBySession(sessionId: Long) {
        checkNotCancelled()
        inserted.removeAll { it.sessionId == sessionId }
    }
}

private suspend fun checkNotCancelled() {
    if (currentCoroutineContext()[Job]?.isCancelled == true) {
        throw CancellationException("coroutine cancelled")
    }
}
