package com.mobilemail.data.model

data class JmapSearchSnippet(
    val emailId: String,
    val subject: String? = null,
    val preview: String? = null
)

data class BatchEmailSetResult(
    val succeeded: Set<String> = emptySet(),
    val failed: Map<String, String> = emptyMap()
) {
    val allSucceeded: Boolean
        get() = failed.isEmpty()
}

data class JmapVacationResponse(
    val id: String = "singleton",
    val isEnabled: Boolean = false,
    val fromDate: String? = null,
    val toDate: String? = null,
    val subject: String? = null,
    val textBody: String? = null,
    val htmlBody: String? = null
)

data class JmapQuota(
    val id: String,
    val name: String,
    val used: Long,
    val hardLimit: Long? = null,
    val warnLimit: Long? = null,
    val resourceType: String = "octets",
    val scope: String = "account"
)
