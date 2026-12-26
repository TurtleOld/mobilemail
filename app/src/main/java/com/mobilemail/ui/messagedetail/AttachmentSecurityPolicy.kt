package com.mobilemail.ui.messagedetail

import java.io.File
import java.util.Locale

internal object AttachmentSecurityPolicy {
    private val blockedExtensions = setOf("apk", "apks", "xapk")
    private val blockedMimeTypes = setOf(
        "application/vnd.android.package-archive",
        "application/vnd.android.apk",
        "application/x-apk",
        "application/x-apks",
        "application/x-xapk",
        "application/vnd.apks",
        "application/vnd.xapk"
    )

    fun isInstallablePackage(filename: String, mimeType: String): Boolean {
        val normalizedMime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (normalizedMime in blockedMimeTypes) return true

        val normalizedName = filename.trim().trimEnd('.', ' ').lowercase(Locale.ROOT)
        val extension = normalizedName.substringAfterLast('.', missingDelimiterValue = "")
        return extension in blockedExtensions
    }

    fun isBlockedStoredFile(storedFile: File, metadataFilename: String, mimeType: String): Boolean {
        return isInstallablePackage(metadataFilename, mimeType) ||
            isInstallablePackage(storedFile.name, mimeType)
    }
}
