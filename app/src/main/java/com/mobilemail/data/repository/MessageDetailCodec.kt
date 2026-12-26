package com.mobilemail.data.repository

import com.mobilemail.data.local.dao.MessageDao
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.InlineResource
import com.mobilemail.data.model.MessageDetail
import com.mobilemail.data.repository.Mappers.toMessageEntity
import com.mobilemail.data.repository.Mappers.withMessageDetail
import org.json.JSONArray
import org.json.JSONObject

internal object MessageDetailCodec {
    fun encodeAddresses(addresses: List<EmailAddress>?): String? {
        if (addresses == null) return null
        val array = JSONArray()
        addresses.forEach { address ->
            val item = JSONObject().put("email", address.email)
            address.name?.let { item.put("name", it) }
            array.put(item)
        }
        return array.toString()
    }

    fun decodeAddresses(encoded: String?): List<EmailAddress>? {
        if (encoded == null) return null
        return runCatching {
            val array = JSONArray(encoded)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(
                        EmailAddress(
                            name = item.optString("name").takeIf { it.isNotBlank() && !item.isNull("name") },
                            email = item.optString("email")
                        )
                    )
                }
            }
        }.getOrNull() ?: emptyList()
    }

    fun encodeAttachments(attachments: List<Attachment>): String {
        val array = JSONArray()
        attachments.forEach { attachment ->
            val item = JSONObject()
                .put("id", attachment.id)
                .put("filename", attachment.filename)
                .put("mime", attachment.mime)
                .put("size", attachment.size)
                .put("isUploaded", attachment.isUploaded)
                .put("isBlobId", attachment.isBlobId)
            attachment.localFilePath?.let { item.put("localFilePath", it) }
            array.put(item)
        }
        return array.toString()
    }

    fun decodeAttachments(encoded: String?): List<Attachment> {
        if (encoded == null) return emptyList()
        return runCatching {
            val array = JSONArray(encoded)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    add(
                        Attachment(
                            id = item.optString("id"),
                            filename = item.optString("filename"),
                            mime = item.optString("mime"),
                            size = item.optLong("size", 0),
                            localFilePath = item.optString("localFilePath")
                                .takeIf { it.isNotBlank() && it != "null" },
                            isUploaded = item.optBoolean("isUploaded", true),
                            isBlobId = item.optBoolean("isBlobId", false)
                        )
                    )
                }
            }
        }.getOrNull() ?: emptyList()
    }

    fun encodeInlineResources(resources: List<InlineResource>): String? {
        if (resources.isEmpty()) return null
        val array = JSONArray()
        resources.forEach { resource ->
            val item = JSONObject()
                .put("contentId", resource.contentId)
                .put("blobId", resource.blobId)
                .put("mime", resource.mime)
                .put("size", resource.size)
            resource.filename?.let { item.put("filename", it) }
            array.put(item)
        }
        return array.toString()
    }

    fun decodeInlineResources(encoded: String?): List<InlineResource> {
        if (encoded == null) return emptyList()
        return runCatching {
            val array = JSONArray(encoded)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val contentId = item.optString("contentId")
                    val blobId = item.optString("blobId")
                    if (contentId.isBlank() || blobId.isBlank()) continue
                    add(
                        InlineResource(
                            contentId = contentId,
                            blobId = blobId,
                            mime = item.optString("mime"),
                            size = item.optLong("size", 0),
                            filename = item.optString("filename")
                                .takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }
        }.getOrNull() ?: emptyList()
    }

    fun encodeStringList(values: List<String>): String? {
        if (values.isEmpty()) return null
        return JSONArray(values).toString()
    }

    fun decodeStringList(encoded: String?): List<String> {
        if (encoded == null) return emptyList()
        return runCatching {
            val array = JSONArray(encoded)
            buildList {
                for (index in 0 until array.length()) {
                    val value = array.optString(index)
                    if (value.isNotBlank()) add(value)
                }
            }
        }.getOrNull() ?: emptyList()
    }

    fun encodeMailboxIds(mailboxIds: Set<String>): String = JSONArray(mailboxIds.toList()).toString()

    fun decodeMailboxIds(encoded: String?): Set<String> {
        if (encoded == null) return emptySet()
        return runCatching {
            val array = JSONArray(encoded)
            buildSet {
                for (index in 0 until array.length()) {
                    add(array.getString(index))
                }
            }
        }.getOrNull() ?: emptySet()
    }
}

internal suspend fun MessageDao.storeMessageDetail(
    detail: MessageDetail,
    accountId: String,
    localAccountId: String
) {
    val existingById = getMessageById(detail.id, localAccountId)
    val folderIds = buildSet {
        addAll(detail.mailboxIds)
        existingById?.let { add(it.folderId) }
    }
    var updated = false
    for (folderId in folderIds) {
        val row = getMessageInFolder(detail.id, folderId, localAccountId)
        if (row != null) {
            updateMessage(row.withMessageDetail(detail))
            updated = true
        }
    }
    if (updated) return
    if (existingById != null) {
        updateMessage(existingById.withMessageDetail(detail))
        return
    }
    val folderId = detail.mailboxIds.firstOrNull() ?: return
    insertMessage(detail.toMessageEntity(folderId, accountId, localAccountId))
}
