package com.mobilemail.util

fun String.isValidEmail(): Boolean {
    val emailRegex = "^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$".toRegex()
    return emailRegex.matches(this)
}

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
