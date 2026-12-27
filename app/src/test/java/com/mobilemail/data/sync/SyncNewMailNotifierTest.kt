package com.mobilemail.data.sync

import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.preferences.SavedSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class SyncNewMailNotifierTest {

    private val session = SavedSession(
        server = "https://auth.pavlova.family",
        email = "user@pavlova.family",
        accountId = "c"
    )

    @Test
    fun `skips notifications on initial cold sync when knownInboxIds is empty`() {
        val result = SyncNewMailNotifier.selectNewNotifications(
            session = session,
            knownInboxIds = emptySet(),
            recentInboxMessages = listOf(message(id = "m1", isUnread = true))
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun `returns notifications only for newly arrived unread messages`() {
        val result = SyncNewMailNotifier.selectNewNotifications(
            session = session,
            knownInboxIds = setOf("old-unread", "old-read"),
            recentInboxMessages = listOf(
                message(
                    id = "new-unread-2",
                    isUnread = true,
                    fromName = "Bob",
                    subject = "Second",
                    snippet = "Preview 2"
                ),
                message(
                    id = "new-read",
                    isUnread = false,
                    fromName = "Alice",
                    subject = "Already read"
                ),
                message(
                    id = "new-unread-1",
                    isUnread = true,
                    fromName = null,
                    fromEmail = "ci@example.com",
                    subject = "First",
                    snippet = ""
                ),
                message(id = "old-unread", isUnread = true, fromName = "Old", subject = "Old")
            )
        )

        assertEquals(listOf("new-unread-1", "new-unread-2"), result.map { it.payload.target.messageId })
        assertEquals("ci@example.com", result[0].payload.fromName)
        assertEquals("First", result[0].payload.subject)
        assertEquals("First", result[0].fallbackBody)
        assertEquals("Bob", result[1].payload.fromName)
        assertEquals("Second", result[1].payload.subject)
        assertEquals("Preview 2", result[1].fallbackBody)
        assertEquals("c", result[1].payload.target.accountId)
        assertEquals("https://auth.pavlova.family", result[1].payload.target.server)
    }

    @Test
    fun `caps notifications per sync cycle`() {
        val recent = (1..8).map { index -> message(id = "new-$index", isUnread = true) }

        val result = SyncNewMailNotifier.selectNewNotifications(
            session = session,
            knownInboxIds = setOf("existing"),
            recentInboxMessages = recent
        )

        assertEquals(SyncNewMailNotifier.MAX_NOTIFICATIONS_PER_SYNC, result.size)
        assertEquals(listOf("new-5", "new-4", "new-3", "new-2", "new-1"), result.map { it.payload.target.messageId })
    }

    private fun message(
        id: String,
        isUnread: Boolean,
        fromName: String? = "Sender",
        fromEmail: String = "sender@example.com",
        subject: String = "Subject $id",
        snippet: String = "Snippet $id"
    ): MessageEntity = MessageEntity(
        localAccountId = "https://auth.pavlova.family|user@pavlova.family",
        id = id,
        threadId = "t-$id",
        folderId = "inbox",
        accountId = "c",
        fromName = fromName,
        fromEmail = fromEmail,
        subject = subject,
        snippet = snippet,
        date = Date(),
        isUnread = isUnread,
        isStarred = false,
        isImportant = false,
        hasAttachments = false,
        size = 100L,
        textBody = null,
        htmlBody = null
    )
}
