package com.mobilemail.data.oauth

/**
 * Выбирает OAuth-скоупы для запроса доступа к почте на основании `scopes_supported`
 * из OAuth Discovery.
 *
 * Stalwart v1+ публикует `urn:ietf:params:oauth:scope:mail` вместо JMAP capability URI
 * (`urn:ietf:params:jmap:*`) и выдаёт токен без почтовых прав, если клиент запросил
 * неподдерживаемые скоупы.
 */
object OAuthScopeResolver {
    private const val SCOPE_OPENID = "openid"
    private const val SCOPE_OFFLINE_ACCESS = "offline_access"
    private const val SCOPE_OAUTH_MAIL = "urn:ietf:params:oauth:scope:mail"
    private const val SCOPE_JMAP_CORE = "urn:ietf:params:jmap:core"
    private const val SCOPE_JMAP_MAIL = "urn:ietf:params:jmap:mail"
    private const val SCOPE_JMAP_SUBMISSION = "urn:ietf:params:jmap:submission"

    private val JMAP_SCOPES = listOf(
        SCOPE_JMAP_CORE,
        SCOPE_JMAP_MAIL,
        SCOPE_JMAP_SUBMISSION
    )

    private val PREFERRED_MAIL_SCOPES = listOf(
        SCOPE_OAUTH_MAIL,
        SCOPE_JMAP_MAIL
    )

    private val MAIL_SCOPE_PATTERN = Regex("(?:^|[:/_])mail(?:$|[:/_])", RegexOption.IGNORE_CASE)

    fun resolve(scopesSupported: List<String>?): List<String> {
        val supportedList = scopesSupported?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (supportedList.isEmpty()) {
            return DeviceFlowClient.DEFAULT_SCOPES
        }

        val supported = supportedList.toSet()
        val mailScopes = resolveMailScopes(supportedList, supported)
        if (mailScopes.isEmpty()) {
            return DeviceFlowClient.DEFAULT_SCOPES
        }

        return buildList {
            if (SCOPE_OPENID in supported) add(SCOPE_OPENID)
            if (SCOPE_OFFLINE_ACCESS in supported) add(SCOPE_OFFLINE_ACCESS)
            mailScopes.forEach { if (it !in this) add(it) }
        }
    }

    private fun resolveMailScopes(
        supportedList: List<String>,
        supported: Set<String>
    ): List<String> = when {
        SCOPE_OAUTH_MAIL in supported -> listOf(SCOPE_OAUTH_MAIL)
        SCOPE_JMAP_MAIL in supported -> JMAP_SCOPES.filter { it in supported }
        else -> listOfNotNull(
            PREFERRED_MAIL_SCOPES.firstOrNull { it in supported }
                ?: supportedList.firstOrNull { MAIL_SCOPE_PATTERN.containsMatchIn(it) }
        )
    }
}
