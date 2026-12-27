package com.mobilemail.data.local.dao

import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.repository.FakeStoredMessageDao
import java.util.Date
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageDaoThreadCountTest {

    @Test
    fun `list upsert with default thread count preserves a known larger count`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(entity(threadCount = 5, contentLoaded = false))
        )
        val incoming = entity(threadCount = 1, contentLoaded = false, subject = "Обновлённая тема")

        dao.upsertListMessages(listOf(incoming))

        val stored = dao.getMessageInFolder(ID, FOLDER, ACCOUNT)
        assertEquals(5, stored?.threadCount)
        assertEquals("Обновлённая тема", stored?.subject)
    }

    @Test
    fun `list upsert with explicit thread count updates stored value`() = runTest {
        val dao = FakeStoredMessageDao(listOf(entity(threadCount = 2)))

        dao.upsertListMessages(listOf(entity(threadCount = 4)))

        assertEquals(4, dao.getMessageInFolder(ID, FOLDER, ACCOUNT)?.threadCount)
    }

    @Test
    fun `list upsert keeps detail fields from loaded row`() = runTest {
        val dao = FakeStoredMessageDao(
            listOf(
                entity(
                    threadCount = 3,
                    contentLoaded = true,
                    textBody = "Полный текст",
                    attachments = """["file.pdf"]"""
                )
            )
        )

        dao.upsertListMessages(listOf(entity(threadCount = 1, contentLoaded = false)))

        val stored = dao.getMessageInFolder(ID, FOLDER, ACCOUNT)
        assertEquals(3, stored?.threadCount)
        assertEquals("Полный текст", stored?.textBody)
        assertEquals("""["file.pdf"]""", stored?.attachments)
    }

    private fun entity(
        threadCount: Int,
        contentLoaded: Boolean = false,
        subject: String = "Тема",
        textBody: String? = null,
        attachments: String? = null
    ) = MessageEntity(
        localAccountId = ACCOUNT,
        id = ID,
        threadId = "thread-1",
        folderId = FOLDER,
        accountId = "acc-1",
        fromName = "Отправитель",
        fromEmail = "sender@example.test",
        subject = subject,
        snippet = "Фрагмент",
        date = Date(1_700_000_000_000L),
        isUnread = false,
        isStarred = false,
        isImportant = false,
        hasAttachments = false,
        size = 10,
        textBody = textBody,
        htmlBody = null,
        contentLoaded = contentLoaded,
        threadCount = threadCount,
        attachments = attachments
    )

    private companion object {
        const val ACCOUNT = "local-account"
        const val FOLDER = "inbox"
        const val ID = "message-1"
    }
}
