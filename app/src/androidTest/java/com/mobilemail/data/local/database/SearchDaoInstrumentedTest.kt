package com.mobilemail.data.local.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mobilemail.data.local.entity.MessageEntity
import java.util.Date
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchDaoInstrumentedTest {
    private lateinit var database: AppDatabase
    private val account = "https://mail.example.com|user@example.com"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { AppDatabase.createMessageFtsTriggers(it.openHelper.writableDatabase) }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `filtered search applies folder flags sender date ordering and paging`() = runBlocking {
        val dao = database.messageDao()
        dao.insertMessages(
            listOf(
                message("m1", "inbox", dateMillis = 3_000, unread = true, starred = true, hasAttachments = true, fromName = "Alice"),
                message("m2", "inbox", dateMillis = 2_000, unread = false, starred = false, hasAttachments = false, fromName = "Bob"),
                message("m3", "archive", dateMillis = 1_000, unread = true, starred = true, hasAttachments = true, fromName = "Alice"),
                message("m4", "inbox", dateMillis = 4_000, unread = true, starred = true, hasAttachments = false, fromName = "Alice")
            )
        )

        val filtered = dao.searchMessagesFiltered(
            localAccountId = account,
            folderId = "inbox",
            senderLike = "%alice%",
            unreadOnly = true,
            hasAttachments = true,
            starredOnly = true,
            importantOnly = false,
            dateFromMillis = 1_500L,
            limit = 10,
            offset = 0
        )
        assertEquals(listOf("m1"), filtered.map { it.id })

        val allInInbox = dao.searchMessagesFiltered(
            localAccountId = account,
            folderId = "inbox",
            senderLike = null,
            unreadOnly = false,
            hasAttachments = false,
            starredOnly = false,
            importantOnly = false,
            dateFromMillis = null,
            limit = 2,
            offset = 0
        )
        assertEquals(listOf("m4", "m1"), allInInbox.map { it.id })

        val secondPage = dao.searchMessagesFiltered(
            localAccountId = account,
            folderId = "inbox",
            senderLike = null,
            unreadOnly = false,
            hasAttachments = false,
            starredOnly = false,
            importantOnly = false,
            dateFromMillis = null,
            limit = 2,
            offset = 2
        )
        assertEquals(listOf("m2"), secondPage.map { it.id })
    }

    @Test
    fun `fts search filters and pages with real triggers`() = runBlocking {
        val dao = database.messageDao()
        dao.insertMessages(
            listOf(
                message("m1", "inbox", dateMillis = 3_000, subject = "Invoice alpha", textBody = "invoice body"),
                message("m2", "inbox", dateMillis = 2_000, subject = "Invoice beta", textBody = "invoice body"),
                message("m3", "inbox", dateMillis = 1_000, subject = "Invoice gamma", textBody = "invoice body"),
                message("m4", "inbox", dateMillis = 4_000, subject = "Other", textBody = "invoice hidden in body")
            )
        )

        val firstPage = dao.searchMessagesFts(
            localAccountId = account,
            matchQuery = "invoice*",
            folderId = "inbox",
            senderLike = null,
            unreadOnly = false,
            hasAttachments = false,
            starredOnly = false,
            importantOnly = false,
            dateFromMillis = null,
            limit = 2,
            offset = 0
        )
        assertEquals(listOf("m4", "m1"), firstPage.map { it.id })

        val secondPage = dao.searchMessagesFts(
            localAccountId = account,
            matchQuery = "invoice*",
            folderId = "inbox",
            senderLike = null,
            unreadOnly = false,
            hasAttachments = false,
            starredOnly = false,
            importantOnly = false,
            dateFromMillis = null,
            limit = 2,
            offset = 2
        )
        assertEquals(listOf("m2", "m3"), secondPage.map { it.id })

        val subjectOnlyFts = dao.searchMessagesFts(
            localAccountId = account,
            matchQuery = "gamma*",
            folderId = null,
            senderLike = null,
            unreadOnly = false,
            hasAttachments = false,
            starredOnly = false,
            importantOnly = false,
            dateFromMillis = null,
            limit = 10,
            offset = 0
        )
        assertEquals(listOf("m3"), subjectOnlyFts.map { it.id })
    }

    private fun message(
        id: String,
        folderId: String,
        dateMillis: Long,
        subject: String = "Subject $id",
        textBody: String = "body",
        unread: Boolean = false,
        starred: Boolean = false,
        hasAttachments: Boolean = false,
        fromName: String = "Sender"
    ) = MessageEntity(
        localAccountId = account,
        id = id,
        threadId = "thread-$id",
        folderId = folderId,
        accountId = "acc-1",
        fromName = fromName,
        fromEmail = "sender@example.com",
        subject = subject,
        snippet = textBody,
        date = Date(dateMillis),
        isUnread = unread,
        isStarred = starred,
        isImportant = false,
        hasAttachments = hasAttachments,
        size = 1024,
        textBody = textBody,
        htmlBody = null,
        syncedAt = dateMillis
    )
}
