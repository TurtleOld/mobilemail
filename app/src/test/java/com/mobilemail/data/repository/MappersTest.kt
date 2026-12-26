package com.mobilemail.data.repository

import com.mobilemail.data.local.entity.FolderEntity
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.BodyPart
import com.mobilemail.data.model.BodyValue
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.FolderRole
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.MessageBody
import com.mobilemail.data.model.MessageDetail
import com.mobilemail.data.model.MessageFlags
import com.mobilemail.data.model.MessageListItem
import com.mobilemail.data.repository.Mappers.toDomainAccount
import com.mobilemail.data.repository.Mappers.toFolder
import com.mobilemail.data.repository.Mappers.toFolderEntity
import com.mobilemail.data.repository.Mappers.toMessageDetail
import com.mobilemail.data.repository.Mappers.toMessageEntity
import com.mobilemail.data.repository.Mappers.toMessageListItem
import com.mobilemail.data.repository.Mappers.withMessageDetail
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class MappersTest {

    @Test
    fun `jmap mailbox roles map to folder roles`() {
        val expected = mapOf(
            "inbox" to FolderRole.INBOX,
            "sent" to FolderRole.SENT,
            "drafts" to FolderRole.DRAFTS,
            "trash" to FolderRole.TRASH,
            "spam" to FolderRole.SPAM,
            "junk" to FolderRole.SPAM,
            "archive" to FolderRole.ARCHIVE,
            "custom" to FolderRole.CUSTOM
        )

        expected.forEach { (role, expectedRole) ->
            val folder = JmapMailbox(id = role, name = "Name $role", role = role, unreadEmails = 3).toFolder()
            assertEquals(expectedRole, folder.role)
            assertEquals(3, folder.unreadCount)
        }
    }

    @Test
    fun `jmap email maps flags subject and fallback sender`() {
        val email = JmapEmail(
            id = "m1",
            threadId = "t1",
            mailboxIds = mapOf("inbox" to true, "archive" to true),
            keywords = mapOf("\$flagged" to true, "\$important" to true),
            size = 42,
            receivedAt = "not-a-date",
            hasAttachment = true,
            preview = null,
            subject = null,
            from = listOf(EmailAddress(name = " ", email = ""))
        )

        val item = email.toMessageListItem { emptyList() }
        val detail = email.toMessageDetail({ emptyList() })

        assertEquals("(без темы)", item.subject)
        assertEquals("unknown", item.from.email)
        assertEquals(null, item.from.name)
        assertTrue(item.flags.unread)
        assertTrue(item.flags.starred)
        assertTrue(item.flags.important)
        assertTrue(item.flags.hasAttachments)
        assertEquals(setOf("inbox", "archive"), detail.mailboxIds)
        assertEquals("(без темы)", detail.subject)
        assertEquals("unknown", detail.from.email)
    }

    @Test
    fun `pending unread override takes precedence over server keyword`() {
        val email = JmapEmail(
            id = "m1",
            threadId = "t1",
            mailboxIds = mapOf("inbox" to true),
            keywords = mapOf("\$seen" to true),
            size = 1,
            receivedAt = "2026-01-02T03:04:05Z"
        )

        val detail = email.toMessageDetail({ emptyList() }, pendingUnread = true)

        assertTrue(detail.flags.unread)
        assertEquals(Date.from(java.time.Instant.parse("2026-01-02T03:04:05Z")), detail.date)
    }

    @Test
    fun `body values are extracted to text and html`() {
        val email = JmapEmail(
            id = "m1",
            threadId = "t1",
            mailboxIds = mapOf("inbox" to true),
            size = 1,
            receivedAt = "2026-01-02T03:04:05Z",
            bodyStructure = JSONObject(),
            bodyValues = mapOf(
                "1" to BodyValue(value = "plain text"),
                "2" to BodyValue(value = "<p>html</p>")
            ),
            textBody = listOf(BodyPart("1", "text/plain")),
            htmlBody = listOf(BodyPart("2", "text/html"))
        )

        val detail = email.toMessageDetail({ emptyList() })

        assertEquals("plain text", detail.body.text)
        assertEquals("<p>html</p>", detail.body.html)
    }

    @Test
    fun `account email resolution follows username and address heuristics`() {
        val account = JmapAccount(
            id = "acc-1",
            name = "Mailbox Name",
            username = "user@example.com",
            isPersonal = true,
            isReadOnly = false
        )

        val resolved = account.toDomainAccount("acc-1", sessionUsername = null)
        assertEquals("user@example.com", resolved.email)
        assertEquals("Mailbox Name", resolved.displayName)

        val fromSession = account.copy(username = null)
            .toDomainAccount("acc-1", sessionUsername = "session@example.com")
        assertEquals("session@example.com", fromSession.email)
    }

    @Test
    fun `folder entity round trips and message entity round trips detail`() {
        val folder = FolderEntity(
            localAccountId = "local",
            id = "inbox",
            accountId = "acc-1",
            name = "Inbox",
            role = FolderRole.INBOX,
            unreadCount = 7
        )
        val roundTrippedFolder = folder.toFolder().toFolderEntity("acc-1", "local")
        assertEquals(folder.id, roundTrippedFolder.id)
        assertEquals(folder.role, roundTrippedFolder.role)
        assertEquals(folder.unreadCount, roundTrippedFolder.unreadCount)

        val detail = MessageDetail(
            id = "m1",
            threadId = "t1",
            mailboxIds = setOf("inbox", "archive"),
            from = EmailAddress("Sender", "sender@example.test"),
            to = listOf(EmailAddress("Recipient", "user@example.test")),
            cc = listOf(EmailAddress(null, "cc@example.test")),
            bcc = null,
            subject = "Hello",
            date = Date(1_000L),
            body = MessageBody(text = "text", html = "<p>html</p>"),
            attachments = listOf(
                Attachment(
                    id = "a1",
                    filename = "file.txt",
                    mime = "text/plain",
                    size = 12,
                    localFilePath = "/tmp/file.txt",
                    isUploaded = false,
                    isBlobId = false
                )
            ),
            flags = MessageFlags(unread = true, starred = true)
        )

        val entity = detail.toMessageEntity("inbox", "acc-1", "local")
        val restored = entity.toMessageDetail()
        assertEquals(detail.id, restored.id)
        assertEquals(detail.mailboxIds, restored.mailboxIds)
        assertEquals(detail.to, restored.to)
        assertEquals(detail.cc, restored.cc)
        assertEquals(detail.body, restored.body)
        assertEquals(detail.attachments, restored.attachments)
        assertEquals(detail.flags, restored.flags)
        assertTrue(entity.contentLoaded)

        val updated = entity.withMessageDetail(detail.copy(subject = "Updated"))
        assertEquals("Updated", updated.subject)
        assertEquals(detail.attachments, updated.toMessageDetail().attachments)
    }

    @Test
    fun `message list item and entity round trip`() {
        val item = MessageListItem(
            id = "m1",
            threadId = "t1",
            from = EmailAddress("Sender", "sender@example.test"),
            subject = "Subject",
            snippet = "snippet",
            date = Date(2_000L),
            flags = MessageFlags(unread = true, important = true),
            size = 55
        )

        val entity = item.toMessageEntity("inbox", "acc-1", "local")
        val restored = entity.toMessageListItem()

        assertEquals(item, restored)
        assertFalse(restored.flags.starred)
    }

    @Test
    fun `message entity default mailbox ids fall back to folder id`() {
        val entity = MessageEntity(
            localAccountId = "local",
            id = "m1",
            threadId = "t1",
            folderId = "inbox",
            accountId = "acc-1",
            fromName = "Sender",
            fromEmail = "sender@example.test",
            subject = "Subject",
            snippet = "snippet",
            date = Date(3_000L),
            isUnread = true,
            isStarred = false,
            isImportant = false,
            hasAttachments = false,
            size = 9,
            textBody = null,
            htmlBody = null
        )

        assertEquals(setOf("inbox"), entity.toMessageDetail().mailboxIds)
        assertEquals("m1", entity.toMessageListItem().id)
    }
}
