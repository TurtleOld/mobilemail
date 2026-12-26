package com.mobilemail.ui.messagedetail.content

import com.mobilemail.domain.model.InlineResource
import java.util.Locale

internal data class InlineImageSource(
    val mimeType: String,
    val filePath: String
)

/**
 * Разрешает ссылки `cid:` из HTML письма в локально закэшированные встроенные изображения.
 *
 * Обслуживаются только растровые изображения из белого списка; всё остальное
 * (SVG, HTML, установочные пакеты и т.п.) отклоняется.
 */
internal object HtmlInlineImageResolver {
    private const val CID_PREFIX = "cid:"
    private val allowedMimeTypes = setOf(
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/gif",
        "image/webp"
    )

    fun isAllowedMimeType(mimeType: String): Boolean {
        val normalized = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return normalized in allowedMimeTypes
    }

    fun normalizeContentId(raw: String): String {
        var value = raw.trim()
        if (value.startsWith(CID_PREFIX, ignoreCase = true)) {
            value = value.substring(CID_PREFIX.length)
        }
        value = value.trim()
        while (value.startsWith("<")) value = value.removePrefix("<")
        while (value.endsWith(">")) value = value.removeSuffix(">")
        return value.trim().lowercase(Locale.ROOT)
    }

    fun isContentIdUrl(url: String?): Boolean =
        url?.trim()?.startsWith(CID_PREFIX, ignoreCase = true) == true

    /** Возвращает Content-ID из URL `cid:...`, либо null для не-cid URL. */
    fun contentIdFromUrl(url: String?): String? {
        val trimmed = url?.trim() ?: return null
        if (!trimmed.startsWith(CID_PREFIX, ignoreCase = true)) return null
        var value = trimmed.substring(CID_PREFIX.length)
        while (value.startsWith("/")) value = value.removePrefix("/")
        value = percentDecode(value)
        val normalized = normalizeContentId(value)
        return normalized.takeIf { it.isNotBlank() }
    }

    fun buildSources(
        resources: List<InlineResource>,
        filesByBlobId: Map<String, String>
    ): Map<String, InlineImageSource> {
        if (resources.isEmpty() || filesByBlobId.isEmpty()) return emptyMap()
        val sources = mutableMapOf<String, InlineImageSource>()
        resources.forEach { resource ->
            if (!isAllowedMimeType(resource.mime)) return@forEach
            val path = filesByBlobId[resource.blobId] ?: return@forEach
            val contentId = normalizeContentId(resource.contentId)
            if (contentId.isNotBlank()) {
                sources[contentId] = InlineImageSource(mimeType = resource.mime, filePath = path)
            }
        }
        return sources
    }

    fun resolve(url: String?, sources: Map<String, InlineImageSource>): InlineImageSource? {
        val contentId = contentIdFromUrl(url) ?: return null
        return sources[contentId]
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val bytes = ArrayList<Byte>(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char == '%' && index + 2 < value.length) {
                val hex = value.substring(index + 1, index + 3)
                val decoded = hex.toIntOrNull(16)
                if (decoded != null) {
                    bytes.add(decoded.toByte())
                    index += 3
                    continue
                }
            }
            bytes.add(char.code.toByte())
            index++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
