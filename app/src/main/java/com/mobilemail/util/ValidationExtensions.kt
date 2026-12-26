package com.mobilemail.util

fun String.normalizeServerUrl(): String {
    val trimmed = trim()
    if (trimmed.isEmpty()) return ""
    val withScheme = if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        trimmed
    } else {
        "https://$trimmed"
    }
    return withScheme.trimEnd('/').trim()
}

fun String.normalizeUrl(): String = normalizeServerUrl()
