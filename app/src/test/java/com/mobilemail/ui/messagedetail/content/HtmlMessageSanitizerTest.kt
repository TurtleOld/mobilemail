package com.mobilemail.ui.messagedetail.content

import android.net.Uri
import android.webkit.WebResourceRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlMessageSanitizerTest {

    @Test
    fun `removes script tags and javascript hrefs`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <p>Hello</p>
            <script>alert(1)</script>
            <a href="javascript:alert(1)">bad</a>
            """.trimIndent()
        )

        assertFalse(sanitized.contains("<script", ignoreCase = true))
        assertFalse(sanitized.contains("javascript:", ignoreCase = true))
        assertTrue(sanitized.contains("Hello"))
    }

    @Test
    fun `removes meta refresh declared with slash separator`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <p>Hello</p>
            <meta/http-equiv="refresh" content="0;url=https://example.com">
            """.trimIndent()
        )

        assertFalse(sanitized.contains("<meta", ignoreCase = true))
        assertFalse(sanitized.contains("example.com", ignoreCase = true))
        assertTrue(sanitized.contains("Hello"))
    }

    @Test
    fun `removes disallowed tags and dangerous subtrees`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <p>Safe</p>
            <iframe src="https://evil.example/frame">fallback</iframe>
            <object data="https://evil.example/obj.swf">obj</object>
            <embed src="https://evil.example/e.swf">
            <base href="https://evil.example/">
            <link rel="stylesheet" href="https://evil.example/a.css">
            <form action="https://evil.example/phish"><input name="pw"><button>Send</button></form>
            <style>body { background: url(https://evil.example/track.png); }</style>
            <noscript><img src="https://evil.example/pixel.png" onerror="alert(1)"></noscript>
            """.trimIndent()
        )

        listOf("<iframe", "<object", "<embed", "<base", "<link", "<form", "<input", "<button", "<style", "<noscript")
            .forEach { tag ->
                assertFalse("Expected $tag to be stripped: $sanitized", sanitized.contains(tag, ignoreCase = true))
            }
        assertFalse(sanitized.contains("evil.example", ignoreCase = true))
        assertFalse(sanitized.contains("onerror", ignoreCase = true))
        assertTrue(sanitized.contains("Safe"))
    }

    @Test
    fun `neutralizes nested and unquoted bypass attempts`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <p>OK</p>
            <scr<script>ipt>alert(1)</scr</script>ipt>
            <img src="https://example.com/a.png" onerror=alert(1) onclick='evil()'>
            <a href="JaVaScRiPt:alert(2)" onmouseover=alert(3)>click</a>
            """.trimIndent()
        )

        assertFalse(sanitized.contains("<script", ignoreCase = true))
        assertFalse(sanitized.contains("onerror", ignoreCase = true))
        assertFalse(sanitized.contains("onclick", ignoreCase = true))
        assertFalse(sanitized.contains("onmouseover", ignoreCase = true))
        assertFalse(sanitized.contains("javascript:", ignoreCase = true))
        assertTrue(sanitized.contains("OK"))
    }

    @Test
    fun `restricts data uris on images to raster image types`() {
        val sanitized = sanitizeHtmlForWebView(
            """
            <img src="data:text/html,<script>alert(1)</script>">
            <img src="data:image/png;base64,iVBORw0KGgo=" alt="pixel">
            """.trimIndent()
        )

        assertFalse(sanitized.contains("data:text/html", ignoreCase = true))
        assertTrue(sanitized.contains("data:image/png;base64,iVBORw0KGgo="))
    }

    @Test
    fun `detects external remote content only for remote images`() {
        assertFalse(hasExternalRemoteContent("<p>Just text</p><a href=\"https://example.com\">Link</a>"))
        assertFalse(hasExternalRemoteContent("<img src=\"data:image/png;base64,iVBORw0KGgo=\">"))
        assertTrue(hasExternalRemoteContent("<img src=\"https://example.com/banner.png\">"))
        assertTrue(hasExternalRemoteContent("<img src=\"http://example.com/banner.png\">"))
        assertTrue(hasExternalRemoteContent("<img src=\"//cdn.example.com/banner.png\">"))
    }

    @Test
    fun `composeResponsiveDocument injects strict csp matching remote content policy`() {
        val blockedDoc = HtmlDocumentComposer.composeResponsiveDocument(
            sourceHtml = "<html><head lang=\"ru\">" +
                "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src *\">" +
                "</head><body><p>Hi</p></body></html>",
            blockRemoteLoads = true
        )
        assertTrue(blockedDoc.contains("default-src 'none'"))
        assertTrue(blockedDoc.contains("script-src 'none'"))
        assertTrue(blockedDoc.contains("frame-src 'none'"))
        assertTrue(blockedDoc.contains("form-action 'none'"))
        assertTrue(blockedDoc.contains("img-src data:"))
        assertFalse(blockedDoc.contains("default-src *"))

        val allowedDoc = HtmlDocumentComposer.composeResponsiveDocument(
            sourceHtml = "<p>Hi</p>",
            blockRemoteLoads = false
        )
        assertTrue(allowedDoc.contains("default-src 'none'"))
        assertTrue(allowedDoc.contains("script-src 'none'"))
        assertTrue(allowedDoc.contains("img-src https: http: data:"))
    }

    @Test
    fun `remote content request policy enforces scheme and consent`() {
        assertFalse(HtmlMessageRemoteContentPolicy.shouldAllowRequest("https", isForMainFrame = false, blockRemoteLoads = true))
        assertFalse(HtmlMessageRemoteContentPolicy.shouldAllowRequest("http", isForMainFrame = false, blockRemoteLoads = true))
        assertTrue(HtmlMessageRemoteContentPolicy.shouldAllowRequest("data", isForMainFrame = false, blockRemoteLoads = true))
        assertTrue(HtmlMessageRemoteContentPolicy.shouldAllowRequest("about", isForMainFrame = true, blockRemoteLoads = true))
        assertTrue(HtmlMessageRemoteContentPolicy.shouldAllowRequest("https", isForMainFrame = false, blockRemoteLoads = false))
        assertFalse(HtmlMessageRemoteContentPolicy.shouldAllowRequest("file", isForMainFrame = false, blockRemoteLoads = false))
        assertFalse(HtmlMessageRemoteContentPolicy.shouldAllowRequest("content", isForMainFrame = false, blockRemoteLoads = false))
        assertFalse(HtmlMessageRemoteContentPolicy.shouldAllowRequest("javascript", isForMainFrame = false, blockRemoteLoads = false))
    }

    @Test
    fun `remote content allowances are scoped to account and cleared on logout`() {
        RemoteContentAllowanceStore.clearAll()
        RemoteContentAllowanceStore.allow("account-a", "msg-1")

        assertTrue(RemoteContentAllowanceStore.isAllowed("account-a", "msg-1"))
        assertFalse(RemoteContentAllowanceStore.isAllowed("account-b", "msg-1"))

        RemoteContentAllowanceStore.clearAccount("account-a")
        assertFalse(RemoteContentAllowanceStore.isAllowed("account-a", "msg-1"))

        RemoteContentAllowanceStore.allow("account-b", "msg-2")
        RemoteContentAllowanceStore.clearAll()
        assertFalse(RemoteContentAllowanceStore.isAllowed("account-b", "msg-2"))
    }

    @Test
    fun `does not open external uri without user gesture`() {
        assertFalse(shouldOpenExternalUri(GestureWebResourceRequest(hasGesture = false)))
    }

    private class GestureWebResourceRequest(
        private val hasGesture: Boolean
    ) : WebResourceRequest {
        override fun getUrl(): Uri = error("URL must not be read for a navigation without gesture")

        override fun isForMainFrame(): Boolean = true

        override fun isRedirect(): Boolean = false

        override fun hasGesture(): Boolean = hasGesture

        override fun getMethod(): String = "GET"

        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }
}
