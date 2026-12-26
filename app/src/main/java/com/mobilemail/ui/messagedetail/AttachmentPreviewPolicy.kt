package com.mobilemail.ui.messagedetail

import java.util.Locale

enum class AttachmentPreviewKind {
    IMAGE,
    PDF,
    EXTERNAL
}

internal object AttachmentPreviewPolicy {
    private val previewableImageMimes = setOf(
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/gif",
        "image/webp",
        "image/bmp"
    )

    fun previewKind(filename: String, mimeType: String): AttachmentPreviewKind {
        if (AttachmentSecurityPolicy.isInstallablePackage(filename, mimeType)) {
            return AttachmentPreviewKind.EXTERNAL
        }
        val normalizedMime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (normalizedMime == "application/pdf") return AttachmentPreviewKind.PDF
        if (normalizedMime in previewableImageMimes) return AttachmentPreviewKind.IMAGE
        return AttachmentPreviewKind.EXTERNAL
    }

    fun isPreviewable(filename: String, mimeType: String): Boolean =
        previewKind(filename, mimeType) != AttachmentPreviewKind.EXTERNAL
}
