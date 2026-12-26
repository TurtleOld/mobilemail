package com.mobilemail.data.security

import com.mobilemail.domain.model.Attachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposeDraftStoreCodecTest {

    @Test
    fun `round trips text prefill attachments and auto signature`() {
        val draft = StoredComposeDraft(
            to = "recipient@example.com, other@example.com",
            cc = "cc@example.com",
            bcc = "bcc@example.com",
            subject = "Re: Отчёт",
            body = "Текст\n\n> цитата",
            attachments = listOf(
                Attachment(
                    id = "blob-1",
                    filename = "report.pdf",
                    mime = "application/pdf",
                    size = 2048L,
                    localFilePath = "/files/queued_attachments/account/report.pdf",
                    isUploaded = false,
                    isBlobId = true
                ),
                Attachment(
                    id = "blob-2",
                    filename = "image.png",
                    mime = "image/png",
                    size = 512L,
                    localFilePath = null,
                    isUploaded = true,
                    isBlobId = false
                )
            ),
            autoSignatureBody = "\n\n--\nИван",
            draftId = "draft-42",
            inReplyTo = listOf("original@example.com"),
            references = listOf("root@example.com", "original@example.com")
        )

        val decoded = ComposeDraftJson.decode(ComposeDraftJson.encode(draft))

        assertEquals(draft, decoded)
    }

    @Test
    fun `decode returns null for corrupted snapshot`() {
        assertNull(ComposeDraftJson.decode("not-json"))
        assertNull(ComposeDraftJson.decode("""{"attachments":[{"id":"broken"}]}"""))
    }

    @Test
    fun `decode keeps empty draft fields`() {
        val decoded = ComposeDraftJson.decode("{}")

        assertEquals(StoredComposeDraft(), decoded)
    }

    @Test
    fun `round trips multiple drafts per account`() {
        val drafts = mapOf(
            "new" to StoredComposeDraft(subject = "Новый", draftId = "draft-1"),
            "reply-token" to StoredComposeDraft(subject = "Re: Тема", body = "> цитата")
        )

        val decoded = ComposeDraftJson.decodeAccount(ComposeDraftJson.encodeAccount(drafts))

        assertEquals(drafts, decoded)
    }
}
