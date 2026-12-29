package com.wbratley.llmchat.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY lastMessageAt DESC, id DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("UPDATE sessions SET lastMessageAt = :lastMessageAt WHERE id = :id")
    suspend fun touch(id: Long, lastMessageAt: Long)

    @Query("UPDATE sessions SET searchEnabled = :enabled WHERE id = :id")
    suspend fun setSearchEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE sessions SET title = :title WHERE id = :id AND (title IS NULL OR title = '')")
    suspend fun setTitleIfBlank(id: Long, title: String)

    /**
     * Atomic: the FKs (ON DELETE CASCADE) remove the session's messages and
     * search events in the same transaction.
     */
    @Transaction
    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: Long)
}
