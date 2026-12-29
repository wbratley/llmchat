package com.wbratley.llmchat.data.local

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SessionEntity::class, MessageEntity::class, SearchEventEntity::class],
    version = 5,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4)
    ]
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun messages(): MessageDao
    abstract fun searchEvents(): SearchEventDao

    companion object {
        const val DB_NAME = "llmchat"
    }
}

/**
 * Manual migrations Room cannot generate.
 */
object ChatMigrations {
    /**
     * v5 adds foreign keys with ON DELETE CASCADE (deleting a session must
     * take its messages and search events with it). Room auto-migrations
     * cannot add foreign keys, so the two affected tables are recreated
     * with identical columns, the data copied across, and the indexes
     * rebuilt.
     */
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL("BEGIN TRANSACTION")
            db.execSQL(
                """
                CREATE TABLE `messages_new` (
                  `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                  `sessionId` INTEGER NOT NULL,
                  `role` TEXT NOT NULL,
                  `partsJson` TEXT NOT NULL,
                  `reasoning` TEXT,
                  `createdAt` INTEGER NOT NULL,
                  `status` TEXT NOT NULL,
                  `error` TEXT,
                  FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO `messages_new` (`id`, `sessionId`, `role`, `partsJson`, `reasoning`,
                  `createdAt`, `status`, `error`)
                SELECT `id`, `sessionId`, `role`, `partsJson`, `reasoning`, `createdAt`, `status`,
                  `error` FROM `messages`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE `messages`")
            db.execSQL("ALTER TABLE `messages_new` RENAME TO `messages`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)"
            )
            db.execSQL(
                """
                CREATE TABLE `search_events_new` (
                  `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                  `sessionId` INTEGER NOT NULL,
                  `messageId` INTEGER NOT NULL,
                  `createdAt` INTEGER NOT NULL,
                  `query` TEXT NOT NULL,
                  `status` TEXT NOT NULL,
                  `kind` TEXT NOT NULL DEFAULT 'SEARCH',
                  `resultsJson` TEXT NOT NULL,
                  FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                  FOREIGN KEY(`messageId`) REFERENCES `messages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO `search_events_new` (`id`, `sessionId`, `messageId`, `createdAt`,
                  `query`, `status`, `kind`, `resultsJson`)
                SELECT `id`, `sessionId`, `messageId`, `createdAt`, `query`, `status`, `kind`,
                  `resultsJson` FROM `search_events`
                """.trimIndent()
            )
            db.execSQL("DROP TABLE `search_events`")
            db.execSQL("ALTER TABLE `search_events_new` RENAME TO `search_events`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_search_events_sessionId` " +
                    "ON `search_events` (`sessionId`)"
            )
            db.execSQL("COMMIT")
            db.execSQL("PRAGMA foreign_keys=ON")
        }
    }
}
