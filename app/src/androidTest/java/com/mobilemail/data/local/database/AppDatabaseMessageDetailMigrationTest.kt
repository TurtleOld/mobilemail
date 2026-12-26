package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailQueryResult
import com.mobilemail.data.model.EmailSubmissionStatus
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.JmapSession
import com.mobilemail.data.repository.MailRepository
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMessageDetailMigrationTest {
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
    fun `migration from 7 to 8 keeps cached message and adds detail fields`() {
        createVersion7DatabaseFromExportedSchema()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*AppDatabase.migrations { emptyMap() })
            .allowMainThreadQueries()
            .build()
        try {
            val db = database.openHelper.writableDatabase
            val columns = messageColumns(db)
            assertTrue(
                columns.containsAll(
                    listOf(
                        "toAddresses",
                        "ccAddresses",
                        "bccAddresses",
                        "attachments",
                        "mailboxIds",
                        "contentLoaded"
                    )
                )
            )
            db.query(
                "SELECT subject, textBody, contentLoaded FROM messages WHERE id = 'm1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Subject m1", cursor.getString(0))
                assertEquals("body", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
            }

            val stored = runBlocking { database.messageDao().getMessageById("m1", "acc") }
            assertNotNull(stored)
            assertFalse(stored!!.contentLoaded)

            runBlocking {
                database.messageDao().updateMessage(
                    stored.copy(
                        toAddresses = """[{"name":"Recipient","email":"to@example.test"}]""",
                        ccAddresses = """[{"email":"cc@example.test"}]""",
                        bccAddresses = """[{"email":"bcc@example.test"}]""",
                        attachments = """[{"id":"blob-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]""",
                        mailboxIds = """["inbox"]""",
                        contentLoaded = true
                    )
                )
            }

            val updated = runBlocking { database.messageDao().getMessageById("m1", "acc") }
            assertNotNull(updated)
            assertTrue(updated!!.contentLoaded)
            assertEquals("""[{"name":"Recipient","email":"to@example.test"}]""", updated.toAddresses)
            assertEquals("""[{"email":"cc@example.test"}]""", updated.ccAddresses)
            assertEquals("""[{"email":"bcc@example.test"}]""", updated.bccAddresses)
            assertEquals(
                """[{"id":"blob-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]""",
                updated.attachments
            )
            assertEquals("""["inbox"]""", updated.mailboxIds)
        } finally {
            database.close()
        }
    }

    @Test
    fun `restarted database reads full copy when folder copies are full and incomplete`() {
        createVersion7DatabaseFromExportedSchema()

        val first = openRoomDatabase()
        try {
            val dao = first.messageDao()
            runBlocking {
                val incomplete = requireNotNull(dao.getMessageById("m1", "acc"))
                dao.insertMessage(
                    incomplete.copy(
                        folderId = "archive",
                        subject = "Archive full copy",
                        textBody = "full body m1",
                        htmlBody = "<p>full html m1</p>",
                        toAddresses = """[{"name":"Recipient","email":"to@example.test"}]""",
                        ccAddresses = """[{"email":"cc@example.test"}]""",
                        bccAddresses = """[{"email":"bcc@example.test"}]""",
                        attachments = """[{"id":"blob-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]""",
                        mailboxIds = """["inbox","archive"]""",
                        contentLoaded = true
                    )
                )
            }
        } finally {
            first.close()
        }

        val restarted = openRoomDatabase()
        try {
            val dao = restarted.messageDao()
            val stored = runBlocking { dao.getMessageById("m1", "acc") }
            assertNotNull(stored)
            assertTrue(stored!!.contentLoaded)
            assertEquals("archive", stored.folderId)
            assertEquals("Archive full copy", stored.subject)

            val repository = MailRepository(
                jmapClient = OfflineDetailJmapApi(),
                messageDao = dao,
                localAccountId = "acc"
            )
            val result = runBlocking { repository.getMessage("m1") }
            assertTrue(result is Result.Success)
            val message = (result as Result.Success).data
            assertEquals("full body m1", message.body.text)
            assertEquals("<p>full html m1</p>", message.body.html)
            assertEquals(listOf("to@example.test"), message.to.map { it.email })
            assertEquals(listOf("cc@example.test"), message.cc?.map { it.email })
            assertEquals(listOf("bcc@example.test"), message.bcc?.map { it.email })
            assertEquals(listOf("file.pdf"), message.attachments.map { it.filename })
        } finally {
            restarted.close()
        }
    }

    @Test
    fun `list refresh copies details from full folder copy after source copy is deleted`() {
        createVersion7DatabaseFromExportedSchema()

        val first = openRoomDatabase()
        try {
            val dao = first.messageDao()
            runBlocking {
                val incomplete = requireNotNull(dao.getMessageById("m1", "acc"))
                dao.insertMessage(
                    incomplete.copy(
                        folderId = "archive",
                        subject = "Archive full copy",
                        textBody = "full body m1",
                        htmlBody = "<p>full html m1</p>",
                        toAddresses = """[{"name":"Recipient","email":"to@example.test"}]""",
                        attachments = """[{"id":"blob-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]""",
                        mailboxIds = """["inbox","archive"]""",
                        contentLoaded = true
                    )
                )
                val inboxRow = requireNotNull(dao.getMessageInFolder("m1", "inbox", "acc"))
                val archiveRow = requireNotNull(dao.getMessageInFolder("m1", "archive", "acc"))
                dao.upsertListMessages(
                    listOf(
                        inboxRow.copy(
                            subject = "Inbox refreshed",
                            textBody = null,
                            htmlBody = null,
                            toAddresses = null,
                            attachments = null,
                            mailboxIds = null,
                            contentLoaded = false
                        )
                    )
                )
                dao.deleteMessage(archiveRow)
            }
        } finally {
            first.close()
        }

        val restarted = openRoomDatabase()
        try {
            val repository = MailRepository(
                jmapClient = OfflineDetailJmapApi(),
                messageDao = restarted.messageDao(),
                localAccountId = "acc"
            )
            val result = runBlocking { repository.getMessage("m1") }
            assertTrue(result is Result.Success)
            val message = (result as Result.Success).data
            assertEquals("Inbox refreshed", message.subject)
            assertEquals("full body m1", message.body.text)
            assertEquals("<p>full html m1</p>", message.body.html)
            assertEquals(listOf("to@example.test"), message.to.map { it.email })
            assertEquals(listOf("file.pdf"), message.attachments.map { it.filename })
        } finally {
            restarted.close()
        }
    }

    private fun openRoomDatabase(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            .addMigrations(*AppDatabase.migrations { emptyMap() })
            .allowMainThreadQueries()
            .build()

    private fun createVersion7DatabaseFromExportedSchema() {
        val statements = loadVersion7SchemaStatements()
        val callback = object : SupportSQLiteOpenHelper.Callback(7) {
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

    private fun loadVersion7SchemaStatements(): List<String> {
        val assetPath = "com.mobilemail.data.local.database.AppDatabase/7.json"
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

    private fun messageColumns(database: SupportSQLiteDatabase): Set<String> {
        val columns = mutableSetOf<String>()
        database.query("PRAGMA table_info(messages)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                columns += cursor.getString(nameIndex)
            }
        }
        return columns
    }

    private class OfflineDetailJmapApi : JmapApi {
        override suspend fun getSession(): JmapSession = throw IOException("offline")

        override suspend fun getMailboxes(accountId: String?): List<JmapMailbox> =
            throw IOException("offline")

        override suspend fun queryEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?
        ): EmailQueryResult = throw IOException("offline")

        override suspend fun getEmails(
            ids: List<String>,
            accountId: String?,
            properties: List<String>?
        ): List<JmapEmail> = throw IOException("offline")

        override suspend fun queryAndGetEmails(
            mailboxId: String?,
            accountId: String?,
            position: Int,
            limit: Int,
            filter: Map<String, Any>?,
            searchText: String?,
            properties: List<String>?
        ): Pair<EmailQueryResult, List<JmapEmail>> = throw IOException("offline")

        override suspend fun updateEmailKeywords(
            emailId: String,
            keywords: Map<String, Boolean>,
            accountId: String?
        ): Boolean = throw IOException("offline")

        override suspend fun deleteEmail(emailId: String, accountId: String?): Boolean =
            throw IOException("offline")

        override suspend fun moveEmail(
            emailId: String,
            fromMailboxId: String,
            toMailboxId: String,
            accountId: String?
        ): Boolean = throw IOException("offline")

        override suspend fun downloadAttachment(
            blobId: String,
            accountId: String?,
            destination: java.io.File,
            onProgress: (Long, Long?) -> Unit
        ): Unit = throw IOException("offline")

        override suspend fun uploadAttachment(
            data: ByteArray,
            mimeType: String,
            filename: String,
            accountId: String?
        ): Attachment = throw IOException("offline")

        override suspend fun sendEmail(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            onBeforeSubmission: (suspend () -> Unit)?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ): String = throw IOException("offline")

        override suspend fun getEmailSubmission(
            submissionId: String,
            accountId: String?
        ): EmailSubmissionStatus = throw IOException("offline")

        override suspend fun saveDraft(
            from: String,
            to: List<String>,
            subject: String,
            body: String,
            attachments: List<Attachment>,
            draftId: String?,
            accountId: String?,
            cc: List<String>,
            bcc: List<String>,
            inReplyTo: List<String>,
            references: List<String>
        ): String = throw IOException("offline")
    }

    private companion object {
        private const val TEST_DB = "app-database-message-detail-migration-test"
        private const val INSERT_MESSAGE = """
            INSERT INTO messages(
                localAccountId, id, threadId, folderId, accountId, fromName, fromEmail,
                subject, snippet, date, isUnread, isStarred, isImportant, hasAttachments,
                size, textBody, htmlBody, syncedAt
            ) VALUES(
                'acc', 'm1', 'thread-1', 'inbox', 'acc', 'Sender', 'sender@example.com',
                'Subject m1', 'snippet', 1700000000000, 1, 0, 0, 0, 1024, 'body', NULL,
                1700000000000
            )
        """
    }
}
