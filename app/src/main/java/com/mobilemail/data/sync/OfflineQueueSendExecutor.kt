package com.mobilemail.data.sync

import android.util.Log
import com.mobilemail.data.local.dao.PendingOperationDao
import com.mobilemail.data.model.Attachment
import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.fold
import com.mobilemail.domain.model.toDomain
import com.mobilemail.domain.repository.IComposeRepository
import com.mobilemail.util.LogRedactor
import org.json.JSONArray
import org.json.JSONObject

/**
 * Выполняет задания очереди типа [OfflineQueueManager.TYPE_SEND].
 *
 * Отдельный объект: отправка требует разбора payload и загрузки вложений, а менеджер
 * очереди отвечает только за статусы заданий.
 */
internal object OfflineQueueSendExecutor {

    /**
     * Отправляет письмо из задания очереди.
     *
     * @param onBeforeSubmission вызывается непосредственно перед запросом EmailSubmission/set,
     *   чтобы завершение процесса после этого момента не привело к слепой повторной отправке.
     */
    suspend fun execute(
        repository: IComposeRepository,
        payload: String,
        fromEmail: String,
        onBeforeSubmission: suspend () -> Unit,
        onPayloadUpdated: suspend (String) -> Unit = {}
    ): Result<Unit> {
        val json = JSONObject(payload)
        val to = json.getJSONArray("to").toStringList()
        val cc = json.optJSONArray("cc").orEmptyToStringList()
        val bcc = json.optJSONArray("bcc").orEmptyToStringList()
        val inReplyTo = json.optJSONArray("inReplyTo").orEmptyToStringList()
        val references = json.optJSONArray("references").orEmptyToStringList()
        val from = json.optString("from").takeIf { it.isNotBlank() && it != "null" } ?: fromEmail
        val identityId = json.optString("identityId").takeIf { it.isNotBlank() && it != "null" }
        val replyTo = json.optJSONArray("replyTo").orEmptyToStringList()
        val sendAt = json.optString("sendAt").takeIf { it.isNotBlank() && it != "null" }
        val sourceAttachments = attachments(payload)
        val jsonAttachments = json.optJSONArray("attachments")
        val attachments = sourceAttachments.mapIndexed { index, attachment ->
            if (attachment.isUploaded) {
                attachment.toDomain()
            } else {
                val bytes = OfflineAttachmentStorage.read(requireNotNull(attachment.localFilePath))
                val uploaded = repository.uploadAttachment(bytes, attachment.mime, attachment.filename).fold(
                    onError = { throw it },
                    onSuccess = { it }
                )
                jsonAttachments?.optJSONObject(index)?.let { item ->
                    item.put("id", uploaded.id)
                    item.put("filename", uploaded.filename)
                    item.put("mime", uploaded.mime)
                    item.put("size", uploaded.size)
                    item.put("localFilePath", attachment.localFilePath)
                    item.put("isUploaded", true)
                }
                onPayloadUpdated(json.toString())
                uploaded
            }
        }
        return repository.sendMessageWithResult(
            from = from,
            to = to,
            subject = json.optString("subject"),
            body = json.optString("body"),
            attachments = attachments,
            draftId = json.optString("draftId").takeIf { it.isNotBlank() && it != "null" },
            onBeforeSubmission = onBeforeSubmission,
            cc = cc,
            bcc = bcc,
            inReplyTo = inReplyTo,
            references = references,
            identityId = identityId,
            replyTo = replyTo,
            sendAt = sendAt
        ).fold(
            onError = { Result.Error(it) },
            onSuccess = { sendResult ->
                if (!sendResult.updateWarning.isNullOrBlank()) {
                    Log.w(
                        "OfflineQueueSendExecutor",
                        "Письмо отправлено, но обновление черновика не выполнено: " +
                            LogRedactor.redact("submissionId=${sendResult.submissionId}, warning=${sendResult.updateWarning}")
                    )
                }
                Result.Success(Unit)
            }
        )
    }

    /**
     * Возвращает вложения из payload задания.
     *
     * @param payload JSON задания отправки.
     * @return Вложения в порядке payload; пустой список, если их нет.
     */
    fun attachments(payload: String): List<Attachment> {
        return JSONObject(payload).optJSONArray("attachments")?.toAttachmentList() ?: emptyList()
    }

    private fun JSONArray.toStringList(): List<String> {
        return buildList {
            for (index in 0 until length()) add(getString(index))
        }
    }

    private fun JSONArray?.orEmptyToStringList(): List<String> =
        this?.toStringList().orEmpty()

    private fun JSONArray.toAttachmentList(): List<Attachment> {
        return buildList {
            for (index in 0 until length()) {
                val item = getJSONObject(index)
                add(
                    Attachment(
                        id = item.getString("id"),
                        filename = item.getString("filename"),
                        mime = item.getString("mime"),
                        size = item.getLong("size"),
                        localFilePath = item.optString("localFilePath").takeIf { it.isNotBlank() && it != "null" },
                        isUploaded = item.optBoolean("isUploaded", true)
                    )
                )
            }
        }
    }
}

/**
 * Сохраняет обновлённый payload операции очереди, не меняя её статус.
 *
 * @return True, если строка операции ещё существовала и была обновлена.
 */
internal suspend fun PendingOperationDao.updateOperationPayload(id: Long, payload: String): Boolean =
    updatePayload(id, payload) > 0

/**
 * Операция исчезла из очереди, пока выполнялось сохранение вложений.
 */
internal class QueueOperationRemovedException(val operationId: Long) :
    Exception("Операция $operationId удалена из очереди")
