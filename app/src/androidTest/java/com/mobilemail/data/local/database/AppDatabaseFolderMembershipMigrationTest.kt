package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseFolderMembershipMigrationTest {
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
    fun `migration keeps messages and fts tracks folder copies`() {
        createVersion6DatabaseFromExportedSchema()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*AppDatabase.migrations { emptyMap() })
            .allowMainThreadQueries()
            .build()
        try {
            val db = database.openHelper.writableDatabase
            db.query("SELECT COUNT(*) FROM messages WHERE id = 'm1'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
            }
            assertPrimaryKey(db)
            assertFtsCount(db, "needle", 1)

            insertFolderCopy(db, folderId = "archive", subject = "needle")
            assertFtsCount(db, "needle", 2)

            insertFolderCopy(db, folderId = "inbox", subject = "changed")
            assertFtsCount(db, "needle", 1)
            assertFtsCount(db, "changed", 1)

            db.execSQL("DELETE FROM messages WHERE folderId = 'inbox' AND id = 'm1'")
            assertFtsCount(db, "changed", 0)
            assertFtsCount(db, "needle", 1)
            db.query("SELECT COUNT(*) FROM messages WHERE id = 'm1'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
            }
        } finally {
            database.close()
        }
    }

    private fun createVersion6DatabaseFromExportedSchema() {
        val statements = loadVersion6SchemaStatements()
        val callback = object : SupportSQLiteOpenHelper.Callback(6) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                statements.forEach(db::execSQL)
                db.execSQL(INSERT_MESSAGE)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(TEST_DB)
            .callback(callback)
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
        helper.use { it.writableDatabase }
    }

    private fun loadVersion6SchemaStatements(): List<String> {
        val assetPath = "com.mobilemail.data.local.database.AppDatabase/6.json"
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val schemaJson = testContext.assets.open(assetPath).bufferedReader().use { it.readText() }
        val database = JSONObject(schemaJson).getJSONObject("database")
        val statements = mutableListOf<String>()
        val entities = database.getJSONArray("entities")
        for (entityIndex in 0 until entities.length()) {
            val entity = entities.getJSONObject(entityIndex)
            val tableName = entity.getString("tableName")
            statements += entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
            val indices = entity.optJSONArray("indices") ?: continue
            for (index in 0 until indices.length()) {
                statements += indices.getJSONObject(index)
                    .getString("createSql")
                    .replace("\${TABLE_NAME}", tableName)
            }
        }
        val setupQueries = database.optJSONArray("setupQueries")
        if (setupQueries != null) {
            for (index in 0 until setupQueries.length()) {
                statements += setupQueries.getString(index)
            }
        }
        return statements
    }

    private fun insertFolderCopy(database: SupportSQLiteDatabase, folderId: String, subject: String) {
        database.execSQL(
            """
            INSERT OR REPLACE INTO messages(
                localAccountId, id, threadId, folderId, accountId, fromName, fromEmail,
                subject, snippet, date, isUnread, isStarred, isImportant, hasAttachments,
                size, textBody, htmlBody, syncedAt
            ) VALUES(
                'acc', 'm1', 'thread-1', '$folderId', 'acc', 'Sender', 'sender@example.com',
                '$subject', 'snippet', 1700000000000, 1, 0, 0, 0, 1024, 'body', NULL,
                1700000000000
            )
            """.trimIndent()
        )
    }

    private fun assertFtsCount(database: SupportSQLiteDatabase, term: String, expected: Int) {
        database.query("SELECT COUNT(*) FROM messages_fts WHERE messages_fts MATCH '$term'").use { cursor ->
            cursor.moveToFirst()
            assertEquals(expected, cursor.getInt(0))
        }
    }

    private fun assertPrimaryKey(database: SupportSQLiteDatabase) {
        database.query("PRAGMA table_info(messages)").use { cursor ->
            val pkPositions = mutableMapOf<String, Int>()
            while (cursor.moveToNext()) {
                pkPositions[cursor.getString(cursor.getColumnIndexOrThrow("name"))] =
                    cursor.getInt(cursor.getColumnIndexOrThrow("pk"))
            }
            assertEquals(1, pkPositions["localAccountId"])
            assertEquals(2, pkPositions["folderId"])
            assertEquals(3, pkPositions["id"])
        }
    }

    private companion object {
        private const val TEST_DB = "app-database-folder-migration-test"
        private const val INSERT_MESSAGE = """
            INSERT INTO messages(
                localAccountId, id, threadId, folderId, accountId, fromName, fromEmail,
                subject, snippet, date, isUnread, isStarred, isImportant, hasAttachments,
                size, textBody, htmlBody, syncedAt
            ) VALUES(
                'acc', 'm1', 'thread-1', 'inbox', 'acc', 'Sender', 'sender@example.com',
                'needle', 'snippet', 1700000000000, 1, 0, 0, 0, 1024, 'body', NULL,
                1700000000000
            )
        """
    }
}
