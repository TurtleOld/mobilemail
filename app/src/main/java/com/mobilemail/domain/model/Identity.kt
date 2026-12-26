package com.mobilemail.domain.model

data class Identity(
    val id: String,
    val name: String? = null,
    val email: String,
    val replyTo: List<String> = emptyList()
)

fun Identity.displayLabel(): String =
    name?.takeIf { it.isNotBlank() }?.let { "$it <$email>" } ?: email
