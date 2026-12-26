package com.mobilemail.ui.messagedetail.content

import com.mobilemail.domain.model.InlineResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlInlineImageResolverTest {

    @Test
    fun `sanitizer keeps well formed cid image sources and strips malformed ones`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <p>Hello</p>
            <img src="cid:logo@01D" alt="logo">
            <img src="cid:broken value">
            <img src="cid:../../etc/passwd">
            """.trimIndent()
        )

        assertTrue(sanitized.contains("src=\"cid:logo@01D\""))
        assertFalse(sanitized.contains("cid:broken"))
        assertFalse(sanitized.contains("cid:../../"))
        assertTrue(sanitized.contains("Hello"))
    }

    @Test
    fun `composeResponsiveDocument allows cid images in strict csp`() {
        val blockedDoc = HtmlDocumentComposer.composeResponsiveDocument(
            sourceHtml = "<p>Hi</p><img src=\"cid:logo@cid\">",
            blockRemoteLoads = true
        )
        assertTrue(blockedDoc.contains("img-src data: cid:"))
        assertTrue(blockedDoc.contains("default-src 'none'"))
        assertFalse(blockedDoc.contains("https:"))

        val allowedDoc = HtmlDocumentComposer.composeResponsiveDocument(
            sourceHtml = "<p>Hi</p>",
            blockRemoteLoads = false
        )
        assertTrue(allowedDoc.contains("img-src https: http: data: cid:"))
    }

    @Test
    fun `resolver maps cid url variants to cached inline image source`() {
        val sources = mapOf(
            "logo@cid" to InlineImageSource(mimeType = "image/png", filePath = "/cache/logo.png")
        )

        assertNotNull(HtmlInlineImageResolver.resolve("cid:logo@cid", sources))
        assertNotNull(HtmlInlineImageResolver.resolve("CID:LOGO@CID", sources))
        assertNotNull(HtmlInlineImageResolver.resolve("cid:<logo@cid>", sources))
        assertNotNull(HtmlInlineImageResolver.resolve("cid:logo%40cid", sources))
        assertNotNull(HtmlInlineImageResolver.resolve("cid://logo@cid", sources))
    }

    @Test
    fun `resolver returns null for unknown content id and non cid urls`() {
        val sources = mapOf(
            "logo@cid" to InlineImageSource(mimeType = "image/png", filePath = "/cache/logo.png")
        )

        assertNull(HtmlInlineImageResolver.resolve("cid:other@cid", sources))
        assertNull(HtmlInlineImageResolver.resolve("https://example.com/logo.png", sources))
        assertNull(HtmlInlineImageResolver.resolve(null, sources))
        assertFalse(HtmlInlineImageResolver.isContentIdUrl("https://example.com/logo.png"))
        assertTrue(HtmlInlineImageResolver.isContentIdUrl("CID:logo@cid"))
    }

    @Test
    fun `build sources ignores non raster mime types and missing files`() {
        val resources = listOf(
            InlineResource(contentId = "logo@cid", blobId = "blob-1", mime = "image/png"),
            InlineResource(contentId = "evil@cid", blobId = "blob-svg", mime = "image/svg+xml"),
            InlineResource(contentId = "missing@cid", blobId = "blob-missing", mime = "image/jpeg")
        )
        val files = mapOf(
            "blob-1" to "/cache/logo.png",
            "blob-svg" to "/cache/evil.svg"
        )

        val sources = HtmlInlineImageResolver.buildSources(resources, files)

        assertEquals(setOf("logo@cid"), sources.keys)
        assertFalse(HtmlInlineImageResolver.isAllowedMimeType("image/svg+xml"))
        assertFalse(HtmlInlineImageResolver.isAllowedMimeType("application/vnd.android.package-archive"))
        assertTrue(HtmlInlineImageResolver.isAllowedMimeType("image/webp"))
    }
}
