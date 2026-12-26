package com.mobilemail.data.repository

import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.InlineResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageDetailCodecAttachmentTest {

    @Test
    fun `legacy cached attachment without provenance is not trusted as blob id`() {
        val legacy = """[{"id":"part-1","filename":"file.pdf","mime":"application/pdf","size":42,"isUploaded":true}]"""

        val decoded = MessageDetailCodec.decodeAttachments(legacy).single()

        assertFalse(decoded.isBlobId)
    }

    @Test
    fun `attachment provenance survives cache round trip`() {
        val attachments = listOf(
            Attachment(id = "blob-1", filename = "one.pdf", mime = "application/pdf", size = 1, isBlobId = true),
            Attachment(id = "part-1", filename = "two.pdf", mime = "application/pdf", size = 2, isBlobId = false)
        )

        val decoded = MessageDetailCodec.decodeAttachments(MessageDetailCodec.encodeAttachments(attachments))

        assertTrue(decoded[0].isBlobId)
        assertFalse(decoded[1].isBlobId)
    }

    @Test
    fun `inline resources survive cache round trip`() {
        val resources = listOf(
            InlineResource(
                contentId = "logo@cid",
                blobId = "blob-inline",
                mime = "image/png",
                size = 12,
                filename = "logo.png"
            )
        )

        val decoded = MessageDetailCodec.decodeInlineResources(
            MessageDetailCodec.encodeInlineResources(resources)
        )

        assertEquals(resources, decoded)
        assertTrue(MessageDetailCodec.decodeInlineResources(null).isEmpty())
    }
}
