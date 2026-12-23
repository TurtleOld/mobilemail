package com.mobilemail.data.repository

import com.mobilemail.domain.common.Result
import com.mobilemail.domain.common.runCatchingSuspend
import com.mobilemail.data.jmap.JmapApi
import com.mobilemail.domain.repository.IAttachmentRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AttachmentRepository(
    private val jmapClient: JmapApi,
    private val cache: IncomingAttachmentCache,
    private val accountKey: String
) : IAttachmentRepository {

    override suspend fun downloadAttachment(
        blobId: String,
        filename: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit
    ): Result<File> = runCatchingSuspend {
        val lockIndex = (accountKey + '\u0000' + blobId).hashCode() and (LOCK_COUNT - 1)
        blobMutexes[lockIndex].withLock {
            withContext(Dispatchers.IO) {
                downloadLocked(blobId, filename, onProgress)
            }
        }
    }

    private suspend fun downloadLocked(
        blobId: String,
        filename: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit
    ): File {
        cache.cachedFile(accountKey, blobId)?.let { cached ->
            onProgress(cached.length(), cached.length())
            return cached
        }

        val pending = cache.beginDownload(accountKey, blobId, filename)
        try {
            jmapClient.downloadAttachment(
                blobId = blobId,
                accountId = null,
                destination = pending.temporary,
                onProgress = onProgress
            )
            cache.commit(pending)
            return pending.target
        } catch (e: Throwable) {
            cache.discard(pending)
            throw e
        }
    }

    private companion object {
        const val LOCK_COUNT = 64
        val blobMutexes = Array(LOCK_COUNT) { Mutex() }
    }
}
