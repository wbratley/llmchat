package com.wbratley.llmchat.domain
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Scripted [ChatRepository] for ViewModel tests.
 *
 * [send]/[retry] emit [script] in order; with [hangAfterScript] the stream
 * stays open until the collecting job is cancelled (to exercise Stop).
 */
class FakeChatRepository : ChatRepository {

    val script = mutableListOf<ChatEvent>()
    var hangAfterScript = false

    val userMessagesSent = mutableListOf<List<ContentPart>>()
    val retriedFailedIds = mutableListOf<Long>()
    val deletedSessionIds = mutableListOf<Long>()
    val sendSettings = mutableListOf<ServerSettings>()
    val retrySettings = mutableListOf<ServerSettings>()
    val sendSearch = mutableListOf<SearchSettings?>()
    val retrySearch = mutableListOf<SearchSettings?>()
    val searchEnabledCalls = mutableListOf<Pair<Long, Boolean>>()

    /** Backing store for [messages]. */
    val messagesFlow = MutableStateFlow<List<ChatMessage>>(emptyList())

    /** Backing store for [sessions]. */
    val sessionsFlow = MutableStateFlow<List<ChatSession>>(emptyList())

    override fun sessions(): Flow<List<ChatSession>> = sessionsFlow

    override fun messages(sessionId: Long): Flow<List<ChatMessage>> = messagesFlow

    override suspend fun createSession(): Long = 1L

    override suspend fun deleteSession(sessionId: Long) {
        deletedSessionIds += sessionId
    }

    override suspend fun setSearchEnabled(sessionId: Long, enabled: Boolean) {
        searchEnabledCalls += sessionId to enabled
    }

    override fun send(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        parts: List<ContentPart>
    ): Flow<ChatEvent> = flow {
        sendSettings += settings
        sendSearch += search
        userMessagesSent += parts
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }

    override fun retry(
        sessionId: Long,
        settings: ServerSettings,
        search: SearchSettings?,
        failedMessageId: Long
    ): Flow<ChatEvent> = flow {
        retrySettings += settings
        retrySearch += search
        retriedFailedIds += failedMessageId
        script.forEach { emit(it) }
        if (hangAfterScript) {
            awaitCancellation()
        }
    }
}

/** Scripted [WebSearcher] for repository tests. */
class FakeWebSearcher : WebSearcher {
    var results: List<SearchResult> = emptyList()
    var shouldThrow: Throwable? = null
    val calls = mutableListOf<Triple<String, String, Int>>()

    override suspend fun search(endpoint: String, query: String, maxResults: Int): List<SearchResult> {
        calls += Triple(endpoint, query, maxResults)
        shouldThrow?.let { throw it }
        return results
    }
}

/** Scripted [NewsFetcher] for repository tests. */
class FakeNewsFetcher : NewsFetcher {
    var clusters: List<NewsCluster> = emptyList()
    var shouldThrow: Throwable? = null
    val calls = mutableListOf<Triple<String, String, Int>>()

    var groups: List<NewsGroup> = listOf(NewsGroup.SPECTRUM)
    var groupsError: IOException? = null
    val newsCalls = mutableListOf<Map<String, String?>>()

    override suspend fun groups(endpoint: String): List<NewsGroup> {
        groupsError?.let { throw it }
        return groups
    }

    override suspend fun news(
        endpoint: String,
        topic: String,
        limit: Int,
        group: String,
        hours: Int?
    ): List<NewsCluster> {
        calls += Triple(endpoint, topic, limit)
        newsCalls += mapOf("endpoint" to endpoint, "topic" to topic, "group" to group, "hours" to hours?.toString())
        shouldThrow?.let { throw it }
        return clusters
    }
}
