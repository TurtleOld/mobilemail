package com.mobilemail.data.repository

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentParserTest {

    @Test
    fun `attachment with blob id is marked cacheable by blob id`() {
        val attachments = AttachmentParser.parseAttachments(part(blobId = "blob-1", partId = "1"))

        assertTrue(attachments.single().isBlobId)
    }

    @Test
    fun `attachment without blob id uses part id but is not marked as blob id`() {
        val attachments = AttachmentParser.parseAttachments(part(blobId = null, partId = "1"))

        assertFalse(attachments.single().isBlobId)
    }

    private fun part(blobId: String?, partId: String): JSONObject = JSONObject().apply {
        put("partId", partId)
        if (blobId != null) put("blobId", blobId)
        put("type", "application")
        put("subtype", "pdf")
        put("size", 42)
        put("disposition", JSONObject().apply {
            put("disposition", "attachment")
            put("params", JSONObject().put("filename", "file.pdf"))
        })
    }
}
