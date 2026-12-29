package com.wbratley.llmchat.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.wbratley.llmchat.domain.ToolKind

/**
 * One web search the model issued, per conversation. The durable log behind
 * the per-message chip in the chat UI.
 */
@Entity(
    tableName = "search_events",
    indices = [Index("sessionId")],
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class SearchEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val sessionId: Long,
    /** The assistant message the search belongs to. */
    val messageId: Long,
    val createdAt: Long,
    val query: String,
    /** [MessageStatus] name. */
    val status: String,
    /** [ToolKind] name: "SEARCH" or "NEWS". */
    @androidx.room.ColumnInfo(defaultValue = "SEARCH") val kind: String,
    /** JSON list of {title, url, snippet} results shown to the model. */
    val resultsJson: String
)
