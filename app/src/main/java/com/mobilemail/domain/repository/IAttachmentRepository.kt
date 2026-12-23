package com.mobilemail.domain.repository

import com.mobilemail.domain.common.Result
import java.io.File

interface IAttachmentRepository {
    suspend fun downloadAttachment(
        blobId: String,
        filename: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): Result<File>
}
