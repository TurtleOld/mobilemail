package com.mobilemail.ui.messagedetail.content

internal object HtmlDocumentComposer {
    private val responsiveStyleBlock = """
        <style>
            img, video {
                max-width: 100%;
                height: auto;
            }
            pre, code {
                white-space: pre-wrap;
                word-wrap: break-word;
                overflow-wrap: break-word;
            }
            body {
                margin: 0;
                padding: 8px;
                word-wrap: break-word;
                overflow-wrap: break-word;
            }
        </style>
    """.trimIndent()

    private const val deviceWidthViewport =
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes\">"

    private val existingViewportRegex = Regex("(?i)<meta[^>]*name\\s*=\\s*['\"]viewport['\"]")
    private val existingCspRegex = Regex("(?is)<meta[^>]*http-equiv\\s*=\\s*['\"]?content-security-policy['\"]?[^>]*>")
    private val headOpenTagRegex = Regex("(?i)<head(\\s[^>]*)?>")
    private val htmlOpenTagRegex = Regex("(?i)<html(\\s[^>]*)?>")

    private val fixedPixelWidthRegex = Regex("(?i)width\\s*[:=]\\s*[\"']?\\s*(\\d{2,4})\\s*(?:px)?\\b")

    private const val WIDE_LAYOUT_THRESHOLD_PX = 480
    private const val MAX_VIEWPORT_WIDTH_PX = 1280

    fun contentSecurityPolicy(blockRemoteLoads: Boolean): String {
        val imgSrc = if (blockRemoteLoads) "data: cid:" else "https: http: data: cid:"
        return listOf(
            "default-src 'none'",
            "script-src 'none'",
            "object-src 'none'",
            "frame-src 'none'",
            "child-src 'none'",
            "form-action 'none'",
            "base-uri 'none'",
            "connect-src 'none'",
            "font-src 'none'",
            "media-src 'none'",
            "worker-src 'none'",
            "manifest-src 'none'",
            "style-src 'unsafe-inline'",
            "img-src $imgSrc"
        ).joinToString("; ")
    }

    fun composeResponsiveDocument(
        sourceHtml: String,
        blockRemoteLoads: Boolean = true,
    ): String {
        val cleanedSource = existingCspRegex.replace(sourceHtml, "")
        val cspMeta = "<meta http-equiv=\"Content-Security-Policy\" content=\"${contentSecurityPolicy(blockRemoteLoads)}\">"
        val headInjection = buildString {
            append(cspMeta)
            append(viewportMetaFor(cleanedSource))
            append(responsiveStyleBlock)
        }
        val headMatch = headOpenTagRegex.find(cleanedSource)
        if (headMatch != null) {
            return cleanedSource.replaceRange(headMatch.range, "${headMatch.value}$headInjection")
        }
        val htmlMatch = htmlOpenTagRegex.find(cleanedSource)
        if (htmlMatch != null) {
            return cleanedSource.replaceRange(htmlMatch.range, "${htmlMatch.value}<head>$headInjection</head>")
        }
        return "<!DOCTYPE html><html><head>$headInjection</head><body>$cleanedSource</body></html>"
    }

    private fun viewportMetaFor(sourceHtml: String): String {
        if (existingViewportRegex.containsMatchIn(sourceHtml)) return ""

        val designWidth = detectFixedLayoutWidth(sourceHtml)
        return if (designWidth != null) {
            "<meta name=\"viewport\" content=\"width=$designWidth, maximum-scale=5.0, user-scalable=yes\">"
        } else {
            deviceWidthViewport
        }
    }

    private fun detectFixedLayoutWidth(sourceHtml: String): Int? {
        return fixedPixelWidthRegex.findAll(sourceHtml)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it >= WIDE_LAYOUT_THRESHOLD_PX }
            .maxOrNull()
            ?.coerceAtMost(MAX_VIEWPORT_WIDTH_PX)
    }
}
