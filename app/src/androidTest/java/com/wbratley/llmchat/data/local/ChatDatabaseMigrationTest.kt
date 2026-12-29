package com.wbratley.llmchat.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration and FK behavior against a real SQLite database (JVM unit tests
 * cannot see the schema).
 */
@RunWith(AndroidJUnit4::class)
class ChatDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun migration4To5_preservesRows_andCascadesDeletes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val helper = MigrationTestHelper(instrumentation, ChatDatabase::class.java)
        val name = "migration_test_${System.nanoTime()}"
        val v4 = helper.createDatabase(name, 4)
        v4.execSQL(
            "INSERT INTO `sessions` (`id`, `title`, `createdAt`, `lastMessageAt`, `searchEnabled`) " +
                "VALUES (1, 't', 1, 1, 0)"
        )
        v4.execSQL(
            "INSERT INTO `messages` (`id`, `sessionId`, `role`, `partsJson`, `reasoning`, " +
                "`createdAt`, `status`, `error`) VALUES (1, 1, 'USER', '[]', NULL, 1, 'OK', NULL)"
        )
        v4.execSQL(
            "INSERT INTO `search_events` (`id`, `sessionId`, `messageId`, `createdAt`, `query`, " +
                "`status`, `kind`, `resultsJson`) VALUES (1, 1, 1, 1, 'q', 'OK', 'SEARCH', '[]')"
        )
        v4.close()

        helper.runMigrationsAndValidate(name, 5, true, ChatMigrations.MIGRATION_4_5)

        val db = Room.databaseBuilder(context, ChatDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(1, count(db, "sessions"))
            assertEquals(1, count(db, "messages"))
            assertEquals(1, count(db, "search_events"))
            runBlocking { db.sessions().delete(1L) }
            assertEquals(0, count(db, "messages"))
            assertEquals(0, count(db, "search_events"))
        } finally {
            db.close()
        }
    }

    @Test
    fun freshDatabase_deletingSession_cascadesToMessagesAndEvents() {
        val db = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val sessionId = db.sessions().insert(SessionEntity(0, "t", 1, 1, false))
                val messageId = db.messages().insert(MessageEntity(0, sessionId, "USER", "[]", null, 1, "OK"))
                db.searchEvents().insert(
                    SearchEventEntity(0, sessionId, messageId, 1, "q", "OK", "SEARCH", "[]")
                )
                db.sessions().delete(sessionId)
            }
            assertEquals(0, count(db, "messages"))
            assertEquals(0, count(db, "search_events"))
        } finally {
            db.close()
        }
    }

    private fun count(db: RoomDatabase, table: String): Int {
        val cursor = db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM `$table`")
        try {
            cursor.moveToFirst()
            return cursor.getInt(0)
        } finally {
            cursor.close()
        }
    }
}
