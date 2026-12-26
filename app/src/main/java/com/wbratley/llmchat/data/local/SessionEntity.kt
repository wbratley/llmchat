package com.wbratley.llmchat.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    /** Null until the first user message titles the session. */
    val title: String?,
    val createdAt: Long,
    val lastMessageAt: Long
)
