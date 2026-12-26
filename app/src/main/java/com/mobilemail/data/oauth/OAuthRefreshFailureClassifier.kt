package com.mobilemail.data.oauth

import com.mobilemail.data.jmap.OAuthTokenExpiredException
import org.json.JSONObject

/**
 * Единая точка решения «токен обновить не удалось — это временный сбой сети
 * или сервер авторизации точно отверг refresh token».
 *
 * При строгой ротации refresh-токенов (Stalwart 1.2.2+) нельзя сбрасывать
 * авторизацию по одному HTTP-коду 400/401/403 (это может быть ошибка прокси
 * или WAF). Токены стираются только при подтверждённом терминальном коде
 * ошибки OAuth (RFC 6749 §5.2) в JSON-теле ответа или при уже подтверждённом
 * [OAuthTokenExpiredException].
 */
sealed class OAuthRefreshFailure {
    data class Transient(val cause: Throwable) : OAuthRefreshFailure()
    data class TerminalAuthFailure(val reason: String, val cause: Throwable) : OAuthRefreshFailure()
}

object OAuthRefreshFailureClassifier {
    private val oauthErrorStatusCodes = setOf(400, 401, 403)
    private val terminalErrorCodes = setOf(
        "invalid_grant",
        "invalid_client",
        "unauthorized_client",
        "access_denied"
    )

    fun classify(error: Throwable): OAuthRefreshFailure {
        if (error is OAuthTokenExpiredException) {
            return OAuthRefreshFailure.TerminalAuthFailure(
                reason = error.message ?: "Токен истёк",
                cause = error
            )
        }
        if (error is OAuthException && error.statusCode in oauthErrorStatusCodes) {
            val oauthErrorCode = extractOAuthErrorCode(error.errorBody)
            if (oauthErrorCode in terminalErrorCodes) {
                return OAuthRefreshFailure.TerminalAuthFailure(reason = error.message, cause = error)
            }
        }
        return OAuthRefreshFailure.Transient(cause = error)
    }

    private fun extractOAuthErrorCode(errorBody: String?): String? {
        if (errorBody.isNullOrBlank()) return null
        return runCatching {
            JSONObject(errorBody).optString("error").trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
