package com.wbratley.llmchat.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    @ColumnInfo(index = true) val sessionId: Long,
    /** [com.wbratley.llmchat.domain.MessageRole] name. */
    val role: String,
    /** kotlinx.serialization JSON of `List<ContentPart>`. */
    val partsJson: String,
    val reasoning: String?,
    val createdAt: Long,
    /** [com.wbratley.llmchat.domain.MessageStatus] name. */
    val status: String,
    /** Why the message failed (null for [com.wbratley.llmchat.domain.MessageStatus.OK]). */
    val error: String? = null
)
