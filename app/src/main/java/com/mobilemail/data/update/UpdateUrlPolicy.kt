package com.mobilemail.data.update

import java.net.URI
import java.util.Locale

/**
 * Ограничивает URL самообновления (API релизов, метаданные и APK-ассет)
 * протоколом HTTPS и allowlist официальных хостов GitHub.
 */
object UpdateUrlPolicy {
    private const val HTTPS_SCHEME = "https"
    private const val HTTPS_PORT = 443

    val ALLOWED_GITHUB_HOSTS: Set<String> = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun isAllowedGithubUrl(url: String): Boolean =
        isAllowedUrl(url, ALLOWED_GITHUB_HOSTS)

    private fun isAllowedUrl(url: String, allowedHosts: Set<String>): Boolean {
        if (url.isBlank() || url.trim() != url) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US)
        return scheme == HTTPS_SCHEME &&
            uri.rawUserInfo == null &&
            !host.isNullOrBlank() &&
            host in allowedHosts &&
            (uri.port == -1 || uri.port == HTTPS_PORT)
    }
}
