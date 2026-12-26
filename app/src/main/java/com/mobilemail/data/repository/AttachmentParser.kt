package com.mobilemail.data.repository

import android.util.Log
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.InlineResource
import com.mobilemail.data.model.JmapBodyPart
import com.mobilemail.data.model.JmapEmail
import org.json.JSONArray
import org.json.JSONObject

object AttachmentParser {
    /**
     * RFC 8621: список файловых вложений опирается на свойство `Email.attachments`.
     * Части с `Content-ID` (`cid:`) считаются встроенными и в файловые вложения не попадают.
     * Если сервер не вернул `attachments`, используется разбор `bodyStructure`.
     */
    fun parseAttachments(email: JmapEmail): List<Attachment> {
        val parts = email.attachments
        if (parts != null) {
            return parseAttachmentParts(parts)
        }
        return parseAttachments(email.bodyStructure)
    }

    /**
     * Встроенные ресурсы письма, на которые ссылается HTML через `cid:`.
     * Источники — свойство `Email.attachments` и `bodyStructure`; части из
     * `bodyStructure` добавляются, если сервер не перечислил их в `attachments`
     * (дедупликация по Content-ID без учёта регистра).
     */
    fun parseInlineResources(email: JmapEmail): List<InlineResource> {
        val resources = mutableListOf<InlineResource>()
        val seenContentIds = mutableSetOf<String>()
        fun addIfNew(resource: InlineResource?) {
            if (resource == null) return
            if (seenContentIds.add(resource.contentId.lowercase())) {
                resources += resource
            }
        }
        email.attachments?.forEach { part -> addIfNew(toInlineResource(part)) }
        val bodyResources = mutableListOf<InlineResource>()
        collectInlineResourcesFromBodyStructure(email.bodyStructure, bodyResources)
        bodyResources.forEach { resource -> addIfNew(resource) }
        return resources
    }

    private fun collectInlineResourcesFromBodyStructure(
        bodyStructure: Any?,
        resources: MutableList<InlineResource>
    ) {
        when (bodyStructure) {
            is JSONObject -> collectInlineResourcesFromJson(bodyStructure, resources)
            is JSONArray -> {
                for (i in 0 until bodyStructure.length()) {
                    bodyStructure.optJSONObject(i)?.let { collectInlineResourcesFromJson(it, resources) }
                }
            }
            else -> Unit
        }
    }

    fun parseAttachments(bodyStructure: Any?): List<Attachment> {
        if (bodyStructure == null) {
            return emptyList()
        }

        val attachments = mutableListOf<Attachment>()

        try {
            when (bodyStructure) {
                is JSONObject -> parseBodyPart(bodyStructure, attachments)
                is JSONArray -> {
                    for (i in 0 until bodyStructure.length()) {
                        parseBodyPart(bodyStructure.getJSONObject(i), attachments)
                    }
                }
                else -> Log.w("AttachmentParser", "bodyStructure неизвестного типа: ${bodyStructure.javaClass.name}")
            }
        } catch (e: Exception) {
            Log.e("AttachmentParser", "Ошибка парсинга вложений", e)
        }

        return attachments
    }

    private fun parseAttachmentParts(parts: List<JmapBodyPart>): List<Attachment> =
        parts.mapNotNull { part ->
            if (!part.cid.isNullOrBlank()) return@mapNotNull null
            val dispositionType = part.disposition.orEmpty()
            val isAttachment = dispositionType.equals("attachment", ignoreCase = true)
            val type = part.type
            val subtype = part.subtype
            val filename = part.name?.takeIf { it.isNotBlank() && it != "null" }
            val isTextPart = type == "text" && (subtype == "plain" || subtype == "html")
            val looksLikeAttachment = if (isTextPart) isAttachment else isAttachment || filename != null
            if (!looksLikeAttachment) return@mapNotNull null
            val blobId = part.blobId?.takeIf { it.isNotBlank() && it != "null" }
            val partId = part.partId?.takeIf { it.isNotBlank() && it != "null" }
            val attachmentId = blobId ?: partId ?: return@mapNotNull null
            val finalFilename = resolveDefaultFilename(filename, isAttachment, type, subtype) ?: return@mapNotNull null
            Attachment(
                id = attachmentId,
                filename = finalFilename,
                mime = mimeOf(type, subtype),
                size = part.size,
                isBlobId = blobId != null
            )
        }

    private fun toInlineResource(part: JmapBodyPart): InlineResource? {
        val contentId = normalizeContentId(part.cid) ?: return null
        val blobId = part.blobId?.takeIf { it.isNotBlank() && it != "null" } ?: return null
        return InlineResource(
            contentId = contentId,
            blobId = blobId,
            mime = mimeOf(part.type, part.subtype),
            size = part.size,
            filename = part.name?.takeIf { it.isNotBlank() && it != "null" }
        )
    }

    private fun collectInlineResourcesFromJson(part: JSONObject, resources: MutableList<InlineResource>) {
        runCatching {
            val (type, subtype) = resolveTypeAndSubtype(part)
            val contentId = normalizeContentId(part.optString("cid", ""))
            val blobId = part.optString("blobId", "").takeIf { it.isNotBlank() && it != "null" }
            if (contentId != null && blobId != null) {
                resources += InlineResource(
                    contentId = contentId,
                    blobId = blobId,
                    mime = mimeOf(type, subtype),
                    size = part.optLong("size", 0),
                    filename = part.optString("name", "").takeIf { it.isNotBlank() && it != "null" }
                )
            }
            val parts = part.optJSONArray("parts") ?: part.optJSONArray("subParts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    parts.optJSONObject(i)?.let { collectInlineResourcesFromJson(it, resources) }
                }
            }
        }.onFailure { Log.e("AttachmentParser", "Ошибка разбора встроенного ресурса", it) }
    }

    private fun normalizeContentId(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var value = raw.trim()
        while (value.startsWith("<")) value = value.removePrefix("<")
        while (value.endsWith(">")) value = value.removeSuffix(">")
        return value.trim().takeIf { it.isNotBlank() && it != "null" }
    }

    private fun mimeOf(type: String, subtype: String): String =
        if (type.isNotEmpty() && subtype.isNotEmpty()) "$type/$subtype" else "application/octet-stream"

    private fun parseBodyPart(part: JSONObject, attachments: MutableList<Attachment>) {
        try {
            val (type, subtype) = resolveTypeAndSubtype(part)
            val dispositionObj = part.optJSONObject("disposition")
            val dispositionStr = part.optString("disposition", "")
            val dispositionType = dispositionObj?.optString("disposition", "") ?: dispositionStr

            val filename = resolveFilename(part, dispositionObj, dispositionStr)
            val hasFilename = !filename.isNullOrBlank() && filename != "null"
            val isAttachment = dispositionType.equals("attachment", ignoreCase = true)
            val isTextPart = type == "text" && (subtype == "plain" || subtype == "html")
            val isInline = part.optString("cid", "").trim().let { it.isNotEmpty() && it != "null" }

            val looksLikeAttachment = if (isTextPart) isAttachment else isAttachment || hasFilename

            if (looksLikeAttachment && !isInline) {
                collectAttachment(part, type, subtype, filename, isAttachment, attachments)
            }

            recurseSubParts(part, attachments)
        } catch (e: Exception) {
            Log.e("AttachmentParser", "Ошибка парсинга части bodyStructure", e)
        }
    }

    private fun resolveTypeAndSubtype(part: JSONObject): Pair<String, String> {
        var type = part.optString("type", "").lowercase()
        var subtype = part.optString("subtype", "").lowercase()
        if (type.contains("/") && subtype.isEmpty()) {
            val split = type.split("/", limit = 2)
            type = split.getOrNull(0) ?: type
            subtype = split.getOrNull(1) ?: subtype
        }
        return type to subtype
    }

    private fun resolveFilename(
        part: JSONObject,
        dispositionObj: JSONObject?,
        dispositionStr: String
    ): String? {
        val fromParams = resolveFilenameFromParams(dispositionObj)
        if (fromParams != null) return fromParams

        val dispStr = dispositionObj?.optString("disposition", "") ?: dispositionStr
        if (dispStr.isNotEmpty()) {
            val match = Regex("filename[*]?=['\"]?([^'\"\\r\\n]+)['\"]?", RegexOption.IGNORE_CASE).find(dispStr)
            match?.groupValues?.get(1)?.let { return it }
        }

        val nameValue = part.optString("name", "")
        return if (nameValue.isNotBlank() && nameValue != "null") nameValue else null
    }

    private fun resolveFilenameFromParams(dispositionObj: JSONObject?): String? {
        val params = dispositionObj?.optJSONObject("params") ?: return null
        val direct = params.optString("filename")
        if (direct.isNotBlank() && direct != "null") return direct
        params.keys().forEach { key ->
            if (key.startsWith("filename")) {
                val value = params.optString(key, "")
                if (value.isNotEmpty() && value != "null") return value
            }
        }
        return null
    }

    private fun collectAttachment(
        part: JSONObject,
        type: String,
        subtype: String,
        filename: String?,
        isAttachment: Boolean,
        attachments: MutableList<Attachment>
    ) {
        val blobId = part.optString("blobId", "")
        val partId = part.optString("partId", "")
        val size = part.optLong("size", 0)

        val isBlobId = blobId.isNotEmpty() && blobId != "null"
        val attachmentId = when {
            isBlobId -> blobId
            partId.isNotEmpty() && partId != "null" -> partId
            else -> ""
        }

        val finalFilename = resolveDefaultFilename(filename, isAttachment, type, subtype)

        if (attachmentId.isNotEmpty() && finalFilename != null) {
            attachments.add(
                Attachment(
                    id = attachmentId,
                    filename = finalFilename,
                    mime = mimeOf(type, subtype),
                    size = size,
                    isBlobId = isBlobId
                )
            )
        }
    }

    private fun resolveDefaultFilename(
        filename: String?,
        isAttachment: Boolean,
        type: String,
        subtype: String
    ): String? {
        if (!filename.isNullOrBlank() && filename != "null") return filename
        if (!isAttachment) return null
        val ext = when {
            subtype.isNotEmpty() -> subtype
            type == "image" -> "jpg"
            type == "application" -> "bin"
            else -> "dat"
        }
        return "attachment.$ext"
    }

    private fun recurseSubParts(part: JSONObject, attachments: MutableList<Attachment>) {
        val parts = part.optJSONArray("parts") ?: part.optJSONArray("subParts") ?: return
        for (i in 0 until parts.length()) {
            parseBodyPart(parts.getJSONObject(i), attachments)
        }
    }
}
