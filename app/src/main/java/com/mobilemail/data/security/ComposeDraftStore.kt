package com.mobilemail.data.security

import android.content.Context
import com.mobilemail.domain.model.Attachment
import org.json.JSONArray
import org.json.JSONObject

/** Локальный снимок редактируемого письма, включая предзаполнение и вложения. */
data class StoredComposeDraft(
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val body: String = "",
    val attachments: List<Attachment> = emptyList(),
    val autoSignatureBody: String? = null,
    val draftId: String? = null,
    val inReplyTo: List<String> = emptyList(),
    val references: List<String> = emptyList()
)

/** Минимальное строковое хранилище, поверх которого работает [SecureComposeDraftStore]. */
interface SecureStringStore {
    fun putString(key: String, value: String?)

    fun getString(key: String): String?

    fun remove(vararg keys: String)

    fun clear(): Boolean
}

/**
 * Зашифрованное хранилище локальных снимков черновиков.
 *
 * Снимки изолированы по аккаунту и ключу черновика, поэтому новый ответ или пересылка
 * не подменяются чужим черновиком, а очистка аккаунта удаляет все его снимки.
 */
interface ComposeDraftStore {
    fun load(accountKey: String, draftKey: String): StoredComposeDraft?

    /** Находит локальный снимок аккаунта, привязанный к серверному [draftId]. */
    fun loadByDraftId(accountKey: String, draftId: String): StoredComposeDraft?

    fun save(accountKey: String, draftKey: String, draft: StoredComposeDraft)

    fun delete(accountKey: String, draftKey: String)

    /** Удаляет все локальные снимки аккаунта, привязанные к серверному [draftId]. */
    fun deleteByDraftId(accountKey: String, draftId: String): List<StoredComposeDraft>

    /** Переносит привязку локальных снимков со старого серверного черновика на новый. */
    fun rebindDraftId(accountKey: String, oldDraftId: String, newDraftId: String)

    fun deleteAccount(accountKey: String): List<StoredComposeDraft>

    fun clearAll(): List<StoredComposeDraft>

    fun attachmentPaths(): Set<String>

    companion object {
        fun forContext(context: Context): ComposeDraftStore = SecureComposeDraftStore(context)
    }
}

class SecureComposeDraftStore internal constructor(
    private val secureStore: SecureStringStore
) : ComposeDraftStore {
    constructor(context: Context) : this(
        KeystoreSecureStore(
            context = context,
            prefsName = PREFERENCES_NAME,
            keyAlias = KEY_ALIAS
        )
    )

    override fun load(accountKey: String, draftKey: String): StoredComposeDraft? =
        readAccount(accountKey)[draftKey]

    override fun loadByDraftId(accountKey: String, draftId: String): StoredComposeDraft? =
        readAccount(accountKey).values.firstOrNull { it.draftId == draftId }

    override fun save(accountKey: String, draftKey: String, draft: StoredComposeDraft) {
        val drafts = readAccount(accountKey).toMutableMap()
        val draftId = draft.draftId
        if (draftId != null) {
            // Один серверный черновик — один локальный снимок: снимок из другого редактора
            // (например, "new" после правки через "drafts") не должен восстанавливать старый текст.
            drafts.entries.removeAll { (key, existing) -> key != draftKey && existing.draftId == draftId }
        }
        drafts[draftKey] = draft
        writeAccount(accountKey, drafts)
        updateIndex(accountKey, present = true)
    }

    override fun delete(accountKey: String, draftKey: String) {
        val drafts = readAccount(accountKey).toMutableMap()
        if (drafts.remove(draftKey) == null) return
        if (drafts.isEmpty()) {
            secureStore.remove(accountStorageKey(accountKey))
            updateIndex(accountKey, present = false)
        } else {
            writeAccount(accountKey, drafts)
        }
    }

    override fun deleteByDraftId(accountKey: String, draftId: String): List<StoredComposeDraft> {
        val drafts = readAccount(accountKey).toMutableMap()
        val removed = drafts.filterValues { it.draftId == draftId }
        if (removed.isEmpty()) return emptyList()
        removed.keys.forEach { drafts.remove(it) }
        if (drafts.isEmpty()) {
            secureStore.remove(accountStorageKey(accountKey))
            updateIndex(accountKey, present = false)
        } else {
            writeAccount(accountKey, drafts)
        }
        return removed.values.toList()
    }

    override fun rebindDraftId(accountKey: String, oldDraftId: String, newDraftId: String) {
        val drafts = readAccount(accountKey)
        var changed = false
        val rebound = drafts.mapValues { (_, draft) ->
            if (draft.draftId == oldDraftId) {
                changed = true
                draft.copy(draftId = newDraftId)
            } else {
                draft
            }
        }
        if (changed) writeAccount(accountKey, rebound)
    }

    override fun deleteAccount(accountKey: String): List<StoredComposeDraft> {
        val removed = readAccount(accountKey).values.toList()
        secureStore.remove(accountStorageKey(accountKey))
        updateIndex(accountKey, present = false)
        return removed
    }

    override fun clearAll(): List<StoredComposeDraft> {
        val removed = readIndex().flatMap { accountKey -> readAccount(accountKey).values }
        check(secureStore.clear()) { "Не удалось очистить черновики" }
        return removed
    }

    override fun attachmentPaths(): Set<String> =
        readIndex()
            .flatMap { accountKey -> readAccount(accountKey).values }
            .flatMap { draft -> draft.attachments }
            .mapNotNull { attachment -> attachment.localFilePath?.takeIf { it.isNotBlank() } }
            .toSet()

    private fun readAccount(accountKey: String): Map<String, StoredComposeDraft> =
        secureStore.getString(accountStorageKey(accountKey))
            ?.let(ComposeDraftJson::decodeAccount)
            .orEmpty()

    private fun writeAccount(accountKey: String, drafts: Map<String, StoredComposeDraft>) {
        secureStore.putString(accountStorageKey(accountKey), ComposeDraftJson.encodeAccount(drafts))
    }

    private fun readIndex(): Set<String> =
        secureStore.getString(INDEX_KEY)
            ?.let(ComposeDraftJson::decodeIndex)
            .orEmpty()

    private fun updateIndex(accountKey: String, present: Boolean) {
        val index = readIndex().toMutableSet()
        if (present) {
            index += accountKey
        } else {
            index -= accountKey
        }
        if (index.isEmpty()) {
            secureStore.remove(INDEX_KEY)
        } else {
            secureStore.putString(INDEX_KEY, ComposeDraftJson.encodeIndex(index))
        }
    }

    private fun accountStorageKey(accountKey: String): String = "account_$accountKey"

    private companion object {
        const val PREFERENCES_NAME = "compose_drafts_v1"
        const val KEY_ALIAS = "mobilemail_compose_drafts_key"
        const val INDEX_KEY = "accounts"
    }
}

internal object ComposeDraftJson {
    fun encode(draft: StoredComposeDraft): String = encodeObject(draft).toString()

    fun decode(raw: String): StoredComposeDraft? = runCatching {
        decodeObject(JSONObject(raw))
    }.getOrNull()

    fun encodeObject(draft: StoredComposeDraft): JSONObject = JSONObject().apply {
        put("to", draft.to)
        put("cc", draft.cc)
        put("bcc", draft.bcc)
        put("subject", draft.subject)
        put("body", draft.body)
        put("autoSignatureBody", draft.autoSignatureBody ?: JSONObject.NULL)
        put("draftId", draft.draftId ?: JSONObject.NULL)
        put("inReplyTo", JSONArray().apply { draft.inReplyTo.forEach { put(it) } })
        put("references", JSONArray().apply { draft.references.forEach { put(it) } })
        put("attachments", JSONArray().apply {
            draft.attachments.forEach { attachment ->
                put(
                    JSONObject().apply {
                        put("id", attachment.id)
                        put("filename", attachment.filename)
                        put("mime", attachment.mime)
                        put("size", attachment.size)
                        put("localFilePath", attachment.localFilePath ?: JSONObject.NULL)
                        put("isUploaded", attachment.isUploaded)
                        put("isBlobId", attachment.isBlobId)
                    }
                )
            }
        })
    }

    fun decodeObject(json: JSONObject): StoredComposeDraft = StoredComposeDraft(
        to = json.optString("to", ""),
        cc = json.optString("cc", ""),
        bcc = json.optString("bcc", ""),
        subject = json.optString("subject", ""),
        body = json.optString("body", ""),
        autoSignatureBody = json.stringOrNull("autoSignatureBody"),
        attachments = decodeAttachments(json.optJSONArray("attachments")),
        draftId = json.stringOrNull("draftId"),
        inReplyTo = decodeStrings(json.optJSONArray("inReplyTo")),
        references = decodeStrings(json.optJSONArray("references"))
    )

    private fun decodeStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optString(index)
                if (value.isNotBlank()) add(value)
            }
        }
    }

    fun encodeAccount(drafts: Map<String, StoredComposeDraft>): String = JSONArray().apply {
        drafts.forEach { (draftKey, draft) ->
            put(
                JSONObject().apply {
                    put("draftKey", draftKey)
                    put("draft", encodeObject(draft))
                }
            )
        }
    }.toString()

    fun decodeAccount(raw: String): Map<String, StoredComposeDraft> = runCatching {
        val array = JSONArray(raw)
        val result = linkedMapOf<String, StoredComposeDraft>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            result[item.getString("draftKey")] = decodeObject(item.getJSONObject("draft"))
        }
        result
    }.getOrDefault(emptyMap())

    fun encodeIndex(accountKeys: Set<String>): String = JSONArray().apply {
        accountKeys.forEach { put(it) }
    }.toString()

    fun decodeIndex(raw: String): Set<String> = runCatching {
        val array = JSONArray(raw)
        val result = linkedSetOf<String>()
        for (index in 0 until array.length()) {
            result += array.getString(index)
        }
        result
    }.getOrDefault(emptySet())

    private fun decodeAttachments(array: JSONArray?): List<Attachment> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    Attachment(
                        id = item.getString("id"),
                        filename = item.getString("filename"),
                        mime = item.optString("mime", "application/octet-stream"),
                        size = item.optLong("size", 0L),
                        localFilePath = item.stringOrNull("localFilePath"),
                        isUploaded = item.optBoolean("isUploaded", true),
                        isBlobId = item.optBoolean("isBlobId", true)
                    )
                )
            }
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key)
    }
}
