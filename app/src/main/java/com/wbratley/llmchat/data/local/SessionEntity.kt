package com.wbratley.llmchat.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    /** Null until the first user message titles the session. */
    val title: String?,
    val createdAt: Long,
    val lastMessageAt: Long,
    /** Web search explicitly enabled for this conversation (off by default). */
    @ColumnInfo(defaultValue = "0")
    val searchEnabled: Boolean
)
