package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseV9MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        context.deleteDatabase(TEST_DB)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun `migration from 8 to 9 preserves data adds sync_state and excludes technical columns from FTS`() {
        createVersion8DatabaseFromExportedSchema()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*AppDatabase.migrations { emptyMap() })
            .allowMainThreadQueries()
            .build()
        try {
            val db = database.openHelper.writableDatabase
            assertEquals(1, countFtsMatches(db, "quarterly*"))
            assertEquals(0, countFtsMatches(db, "mail.internal.test"))
            assertEquals(0, countFtsMatches(db, "acc-secret-token"))
            assertEquals(0, countFtsMatches(db, "folder-uuid-99"))
            assertEquals(0, countFtsMatches(db, "msg-uuid-77"))

            val message = runBlocking { database.messageDao().getMessageById("msg-uuid-77", LOCAL_ACCOUNT) }
            assertEquals("Quarterly report", message?.subject)

            val folder = runBlocking { database.folderDao().getFolderById("folder-uuid-99", LOCAL_ACCOUNT) }
            assertEquals("Inbox", folder?.name)

            val pendingCount = runBlocking { database.pendingOperationDao().getAll().size }
            assertEquals(1, pendingCount)

            db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='sync_state'").use { cursor ->
                assertTrue(cursor.moveToFirst())
            }
        } finally {
            database.close()
        }
    }

    private fun countFtsMatches(db: SupportSQLiteDatabase, query: String): Int =
        db.query("SELECT COUNT(*) FROM messages_fts WHERE messages_fts MATCH ?", arrayOf(query)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun createVersion8DatabaseFromExportedSchema() {
        val assetText = InstrumentationRegistry.getInstrumentation()
            .context
            .assets
            .open("com.mobilemail.data.local.database.AppDatabase/8.json")
            .bufferedReader()
            .use { it.readText() }
        val databaseSchema = JSONObject(assetText).getJSONObject("database")
        val entities = databaseSchema.getJSONArray("entities")
        val setupQueries = databaseSchema.getJSONArray("setupQueries")

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DB)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val tableName = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", tableName))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(
                                    indices.getJSONObject(j)
                                        .getString("createSql")
                                        .replace("\${TABLE_NAME}", tableName)
                                )
                            }
                        }
                        for (i in 0 until setupQueries.length()) {
                            db.execSQL(setupQueries.getString(i))
                        }
                        db.execSQL(
                            """
                            INSERT INTO folders(localAccountId, id, accountId, name, role, unreadCount, queryState, syncedAt)
                            VALUES('$LOCAL_ACCOUNT', 'folder-uuid-99', 'acc-secret-token', 'Inbox', 'INBOX', 1, 'qs-1', 1000)
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO messages(
                                localAccountId, id, threadId, folderId, accountId, fromName, fromEmail,
                                subject, snippet, date, isUnread, isStarred, isImportant, hasAttachments,
                                size, textBody, htmlBody, syncedAt, contentLoaded
                            ) VALUES(
                                '$LOCAL_ACCOUNT', 'msg-uuid-77', 'thread-1', 'folder-uuid-99', 'acc-secret-token',
                                'Alice', 'alice@sender.example', 'Quarterly report', 'Summary', 1000,
                                1, 0, 0, 0, 100, 'quarterly numbers attached', NULL, 1000, 0
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO pending_operations(
                                type, server, email, accountId, payload, status, attemptCount, createdAt, updatedAt
                            ) VALUES('mark_read', 'https://mail.internal.test', 'owner@mail.internal.test', 'acc-secret-token', '{}', 'PENDING', 0, 1000, 1000)
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
    }

    private companion object {
        const val TEST_DB = "mobilemail_v9_migration_test.db"
        const val LOCAL_ACCOUNT = "https://mail.internal.test|owner@mail.internal.test"
    }
}
