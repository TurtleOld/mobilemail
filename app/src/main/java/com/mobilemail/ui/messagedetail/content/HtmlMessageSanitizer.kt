package com.mobilemail.ui.messagedetail.content

import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

private const val DANGEROUS_ELEMENTS_SELECTOR =
    "script, iframe, frame, frameset, object, embed, applet, base, meta, link, " +
        "form, input, button, textarea, select, option, style, noscript, template, " +
        "svg, math, audio, video, source, track, portal"

private val allowedImageDataUriRegex = Regex(
    pattern = "^data:image/(png|jpe?g|gif|webp);base64,[A-Za-z0-9+/=\\s]+$",
    option = RegexOption.IGNORE_CASE
)

private val allowedCidImageUriRegex = Regex(
    pattern = "^cid:[A-Za-z0-9._%+@=~!*()-]{1,512}$",
    option = RegexOption.IGNORE_CASE
)

private val htmlAllowlist: Safelist = Safelist.none()
    .addTags(
        "a", "b", "blockquote", "br", "caption", "cite", "code", "col", "colgroup",
        "dd", "del", "details", "div", "dl", "dt", "em", "figcaption", "figure",
        "h1", "h2", "h3", "h4", "h5", "h6", "hr", "i", "img", "ins", "li", "mark",
        "ol", "p", "pre", "q", "s", "small", "span", "strike", "strong", "sub",
        "summary", "sup", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "u", "ul"
    )
    .addAttributes("a", "href", "title")
    .addAttributes("blockquote", "cite")
    .addAttributes("col", "span", "width")
    .addAttributes("colgroup", "span", "width")
    .addAttributes("img", "src", "alt", "title", "width", "height")
    .addAttributes("ol", "start", "type", "reversed")
    .addAttributes("q", "cite")
    .addAttributes("table", "summary", "width", "border", "cellpadding", "cellspacing")
    .addAttributes("td", "colspan", "rowspan", "width", "align", "valign")
    .addAttributes("th", "colspan", "rowspan", "width", "align", "valign", "scope")
    .addAttributes("li", "value")
    .addAttributes(":all", "dir", "lang")
    .addProtocols("a", "href", "http", "https", "mailto")
    .addProtocols("blockquote", "cite", "http", "https")
    .addProtocols("q", "cite", "http", "https")
    .addProtocols("img", "src", "http", "https", "data", "cid")
    .preserveRelativeLinks(false)

/**
 * Sanitizes email HTML using a parser-based allowlist cleaner.
 *
 * Strips dangerous elements together with their subtrees before running the
 * strict allowlist cleaner so nested or malformed tags cannot survive a pass.
 */
internal fun sanitizeHtmlForWebView(rawHtml: String): String {
    if (rawHtml.isBlank()) return ""

    val outputSettings = Document.OutputSettings()
        .prettyPrint(false)
        .escapeMode(org.jsoup.nodes.Entities.EscapeMode.base)

    val parsed = Jsoup.parseBodyFragment(rawHtml)
    parsed.outputSettings(outputSettings)
    parsed.select(DANGEROUS_ELEMENTS_SELECTOR).remove()

    val cleaned = Cleaner(htmlAllowlist).clean(parsed)
    cleaned.outputSettings(outputSettings)

    // Restrict data: URIs on <img> to raster image types only, and keep only well-formed cid: refs.
    cleaned.select("img[src]").forEach { img ->
        val src = img.attr("src").trim()
        if (src.startsWith("data:", ignoreCase = true) && !allowedImageDataUriRegex.matches(src)) {
            img.removeAttr("src")
        }
        if (src.startsWith("cid:", ignoreCase = true) && !allowedCidImageUriRegex.matches(src)) {
            img.removeAttr("src")
        }
    }

    return cleaned.body().html()
}

/**
 * Returns whether the sanitized HTML references external network resources
 * (such as remote images) that would be blocked when remote loading is off.
 */
internal fun hasExternalRemoteContent(sanitizedHtml: String): Boolean {
    if (sanitizedHtml.isBlank()) return false
    val document = Jsoup.parseBodyFragment(sanitizedHtml)
    return document.select("img[src]").any { element ->
        val src = element.attr("src").trim().lowercase(Locale.ROOT)
        src.startsWith("https://") || src.startsWith("http://") || src.startsWith("//")
    }
}
