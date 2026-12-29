package com.wbratley.llmchat.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.wbratley.llmchat.domain.ToolKind

/**
 * One web search the model issued, per conversation. The durable log behind
 * the per-message chip in the chat UI.
 */
@Entity(tableName = "search_events", indices = [Index("sessionId")])
data class SearchEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val sessionId: Long,
    /** The assistant message the search belongs to (0 = not yet persisted). */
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
