package com.mobilemail.ui.newmessage

import com.mobilemail.domain.model.Attachment
import com.mobilemail.domain.model.EmailAddress
import com.mobilemail.domain.model.MessageBody
import com.mobilemail.domain.model.MessageDetail
import com.mobilemail.domain.model.MessageFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class ComposePrefillStoreTest {

    private val prefillText = ComposePrefillText(
        replyPrefix = "Re:",
        forwardPrefix = "Fwd:",
        forwardedHeader = "---------- Пересланное сообщение ----------",
        fromLabel = "От:",
        dateLabel = "Дата:",
        subjectLabel = "Тема:",
        toLabel = "Кому:",
        ccLabel = "Копия:",
        quotedHeaderFormat = "%1\$s %2\$s пишет:"
    )

    private fun message(
        from: String = "sender@example.com",
        to: List<String> = listOf("me@example.com", "Bob <bob@example.com>"),
        cc: List<String> = listOf("carol@example.com"),
        references: List<String> = listOf("root@example.com"),
        messageId: List<String> = listOf("original@example.com"),
        inReplyTo: List<String> = emptyList(),
        attachments: List<Attachment> = emptyList()
    ) = MessageDetail(
        id = "message-1",
        threadId = "thread-1",
        from = EmailAddress(name = "Sender", email = from),
        to = to.map { parseAddress(it) },
        cc = cc.map { parseAddress(it) },
        subject = "Тема письма",
        date = Date(1_700_000_000_000L),
        body = MessageBody(text = "Первая строка\nВторая строка"),
        attachments = attachments,
        flags = MessageFlags(unread = false),
        messageId = messageId,
        inReplyTo = inReplyTo,
        references = references
    )

    private fun parseAddress(raw: String): EmailAddress {
        val match = Regex("^(.*) <([^>]+)>$").matchEntire(raw)
        return if (match != null) {
            EmailAddress(name = match.groupValues[1], email = match.groupValues[2])
        } else {
            EmailAddress(email = raw)
        }
    }

    @Test
    fun `reply prefills in-reply-to and full references chain`() {
        val token = ComposePrefillStore.createReplyDraft(
            message(references = listOf("root@example.com", "second@example.com")),
            currentUserEmail = "me@example.com",
            action = ReplyAction.REPLY,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)
        assertNotNull(prefill)
        assertEquals("sender@example.com", prefill!!.to)
        assertEquals(listOf("original@example.com"), prefill.inReplyTo)
        assertEquals(
            listOf("root@example.com", "second@example.com", "original@example.com"),
            prefill.references
        )
        assertTrue(prefill.body.contains("> Первая строка"))
        assertFalse(prefill.subject.startsWith("Re: Re:"))
    }

    @Test
    fun `reply builds references from in-reply-to when original has no references`() {
        val token = ComposePrefillStore.createReplyDraft(
            message(
                messageId = listOf("current@example.com"),
                references = emptyList(),
                inReplyTo = listOf("parent@example.com")
            ),
            currentUserEmail = "me@example.com",
            action = ReplyAction.REPLY,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)!!
        assertEquals(listOf("current@example.com"), prefill.inReplyTo)
        assertEquals(
            listOf("parent@example.com", "current@example.com"),
            prefill.references
        )
    }

    @Test
    fun `reply all puts sender in to and distributed recipients in cc with case-insensitive dedupe`() {
        val token = ComposePrefillStore.createReplyDraft(
            message(
                from = "Sender@Example.com",
                to = listOf(
                    "me@example.com",
                    "BOB@example.com",
                    "sender@example.com",
                    "dave@example.com"
                ),
                cc = listOf(
                    "bob@example.com",
                    "Carol@Example.com",
                    "ME@example.com",
                    "carol@example.com"
                )
            ),
            currentUserEmail = "me@example.com",
            action = ReplyAction.REPLY_ALL,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)!!
        assertEquals("Sender@Example.com", prefill.to)
        assertEquals("BOB@example.com, dave@example.com, Carol@Example.com", prefill.cc)
        assertEquals(listOf("original@example.com"), prefill.inReplyTo)
        assertTrue(prefill.references.contains("original@example.com"))
    }

    @Test
    fun `reply all from current user still selects a primary recipient`() {
        val token = ComposePrefillStore.createReplyDraft(
            message(
                from = "me@example.com",
                to = listOf("me@example.com", "bob@example.com", "carol@example.com"),
                cc = listOf("dave@example.com")
            ),
            currentUserEmail = "ME@example.com",
            action = ReplyAction.REPLY_ALL,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)!!
        assertEquals("bob@example.com", prefill.to)
        assertEquals("carol@example.com, dave@example.com", prefill.cc)
    }

    @Test
    fun `forward keeps attachments and copies cc into forwarded block without thread headers`() {
        val attachments = listOf(
            Attachment(id = "blob-report", filename = "report.pdf", mime = "application/pdf", size = 10),
            Attachment(id = "part-2", filename = "inline.png", mime = "image/png", size = 5, isBlobId = false)
        )
        val token = ComposePrefillStore.createReplyDraft(
            message(
                from = "sender@example.com",
                to = listOf("me@example.com"),
                cc = listOf("carol@example.com", "dave@example.com"),
                attachments = attachments
            ),
            currentUserEmail = "me@example.com",
            action = ReplyAction.FORWARD,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)!!
        assertEquals("", prefill.to)
        assertEquals("", prefill.cc)
        assertEquals(listOf("blob-report"), prefill.attachments.map { it.id })
        assertTrue(prefill.body.contains("Копия: carol@example.com, dave@example.com"))
        assertTrue(prefill.body.contains("---------- Пересланное сообщение ----------"))
        assertTrue(prefill.inReplyTo.isEmpty())
        assertTrue(prefill.references.isEmpty())
    }

    @Test
    fun `forward without cc has no cc header`() {
        val token = ComposePrefillStore.createReplyDraft(
            message(to = listOf("me@example.com"), cc = emptyList()),
            currentUserEmail = "me@example.com",
            action = ReplyAction.FORWARD,
            text = prefillText
        )

        val prefill = ComposePrefillStore.consume(token)!!
        assertFalse(prefill.body.contains("Копия:"))
    }

    @Test
    fun `draft edit token round trips and resolves deterministic draft key`() {
        val token = ComposePrefillStore.draftEditToken("draft/42:abc")

        assertEquals("draft/42:abc", ComposePrefillStore.draftEditIdFromToken(token))
        assertEquals(token, ComposePrefillStore.draftKeyForToken(token))
        assertNull(ComposePrefillStore.draftEditIdFromToken("reply:message-1"))
        assertNull(ComposePrefillStore.draftEditIdFromToken("-"))
        assertNull(ComposePrefillStore.consume(token))
    }
}
