package com.mobilemail.data.model

data class JmapIdentity(
    val id: String,
    val name: String? = null,
    val email: String,
    val replyTo: List<String> = emptyList()
)
