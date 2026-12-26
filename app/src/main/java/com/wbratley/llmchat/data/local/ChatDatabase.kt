package com.wbratley.llmchat.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [SessionEntity::class, MessageEntity::class],
    version = 1
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun messages(): MessageDao

    companion object {
        const val DB_NAME = "llmchat"
    }
}
