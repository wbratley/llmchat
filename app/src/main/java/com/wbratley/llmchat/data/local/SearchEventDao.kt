package com.wbratley.llmchat.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SearchEventDao {
    @Insert
    suspend fun insert(event: SearchEventEntity): Long

    @Query("SELECT * FROM search_events WHERE sessionId = :sessionId ORDER BY createdAt, id")
    fun observeBySession(sessionId: Long): Flow<List<SearchEventEntity>>

    @Query("DELETE FROM search_events WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: Long)

    @Query("DELETE FROM search_events WHERE messageId = :messageId")
    suspend fun deleteByMessage(messageId: Long)
}
