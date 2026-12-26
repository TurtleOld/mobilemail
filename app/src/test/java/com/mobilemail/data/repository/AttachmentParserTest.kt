package com.mobilemail.data.repository

import com.mobilemail.data.model.JmapBodyPart
import com.mobilemail.data.model.JmapEmail
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    @Test
    fun `rfc attachments property separates cid inline images from file attachments`() {
        val email = sampleEmail(
            attachments = listOf(
                JmapBodyPart(
                    partId = "2",
                    blobId = "blob-inline",
                    size = 12,
                    name = "logo.png",
                    type = "image",
                    subtype = "png",
                    disposition = "inline",
                    cid = "<logo@cid>"
                ),
                JmapBodyPart(
                    partId = "3",
                    blobId = "blob-pdf",
                    size = 42,
                    name = "report.pdf",
                    type = "application",
                    subtype = "pdf",
                    disposition = "attachment"
                )
            )
        )

        val attachments = AttachmentParser.parseAttachments(email)
        val inline = AttachmentParser.parseInlineResources(email)

        assertEquals(listOf("report.pdf"), attachments.map { it.filename })
        assertTrue(attachments.single().isBlobId)
        assertEquals(1, inline.size)
        assertEquals("logo@cid", inline.single().contentId)
        assertEquals("blob-inline", inline.single().blobId)
        assertEquals("image/png", inline.single().mime)
    }

    @Test
    fun `empty rfc attachments property is authoritative over body structure`() {
        val email = sampleEmail(
            attachments = emptyList(),
            bodyStructure = JSONObject().apply {
                put("partId", "1")
                put("blobId", "blob-1")
                put("type", "application")
                put("subtype", "pdf")
                put("disposition", "attachment")
                put("name", "file.pdf")
            }
        )

        assertTrue(AttachmentParser.parseAttachments(email).isEmpty())
    }

    @Test
    fun `body structure fallback skips cid parts and exposes inline resources`() {
        val bodyStructure = JSONObject().apply {
            put("partId", "0")
            put("type", "multipart")
            put("subtype", "mixed")
            put(
                "parts",
                org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("partId", "1")
                        put("blobId", "blob-inline")
                        put("type", "image")
                        put("subtype", "png")
                        put("name", "logo.png")
                        put("cid", "<logo@cid>")
                        put("disposition", "inline")
                    })
                    put(part(blobId = "blob-pdf", partId = "2"))
                }
            )
        }
        val email = sampleEmail(attachments = null, bodyStructure = bodyStructure)

        val attachments = AttachmentParser.parseAttachments(email)
        val inline = AttachmentParser.parseInlineResources(email)

        assertEquals(listOf("file.pdf"), attachments.map { it.filename })
        assertEquals("logo@cid", inline.single().contentId)
    }

    @Test
    fun `inline resources merge rfc attachments with body structure and deduplicate`() {
        val bodyStructure = JSONObject().apply {
            put("partId", "0")
            put("type", "multipart")
            put("subtype", "related")
            put(
                "parts",
                org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("partId", "1")
                        put("blobId", "blob-a")
                        put("type", "image")
                        put("subtype", "png")
                        put("cid", "<a@cid>")
                    })
                    put(JSONObject().apply {
                        put("partId", "2")
                        put("blobId", "blob-b")
                        put("type", "image")
                        put("subtype", "jpeg")
                        put("name", "b.jpg")
                        put("cid", "<b@cid>")
                    })
                }
            )
        }
        val email = sampleEmail(
            attachments = listOf(
                JmapBodyPart(
                    partId = "1",
                    blobId = "blob-a",
                    size = 10,
                    name = "a.png",
                    type = "image",
                    subtype = "png",
                    disposition = "inline",
                    cid = "<a@cid>"
                ),
                JmapBodyPart(
                    partId = "3",
                    blobId = "blob-pdf",
                    size = 42,
                    name = "report.pdf",
                    type = "application",
                    subtype = "pdf",
                    disposition = "attachment"
                )
            ),
            bodyStructure = bodyStructure
        )

        val inline = AttachmentParser.parseInlineResources(email)

        assertEquals(listOf("a@cid", "b@cid"), inline.map { it.contentId })
        assertEquals(listOf("blob-a", "blob-b"), inline.map { it.blobId })
        assertEquals("image/jpeg", inline[1].mime)
    }

    @Test
    fun `inline resources from body structure are kept when rfc attachments list is empty`() {
        val bodyStructure = JSONObject().apply {
            put("partId", "0")
            put("type", "multipart")
            put("subtype", "related")
            put(
                "parts",
                org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("partId", "1")
                        put("blobId", "blob-inline")
                        put("type", "image")
                        put("subtype", "gif")
                        put("cid", "<logo@cid>")
                    })
                }
            )
        }
        val email = sampleEmail(attachments = emptyList(), bodyStructure = bodyStructure)

        val inline = AttachmentParser.parseInlineResources(email)

        assertEquals(1, inline.size)
        assertEquals("logo@cid", inline.single().contentId)
        assertEquals("blob-inline", inline.single().blobId)
        assertEquals("image/gif", inline.single().mime)
    }

    private fun sampleEmail(
        attachments: List<JmapBodyPart>?,
        bodyStructure: Any? = null
    ): JmapEmail = JmapEmail(
        id = "m1",
        threadId = "t1",
        mailboxIds = mapOf("inbox" to true),
        size = 10,
        receivedAt = "2026-01-02T03:04:05Z",
        attachments = attachments,
        bodyStructure = bodyStructure
    )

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
