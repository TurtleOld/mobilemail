package com.mobilemail.data.oauth

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object OAuthOriginValidator {
    fun requireHttpsOrigin(url: String, label: String): HttpUrl {
        val parsed = url.trim().toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Некорректный URL для $label")
        require(parsed.isHttps) {
            "$label должен использовать схему https://"
        }
        require(parsed.host.isNotBlank()) {
            "$label должен содержать корректный host"
        }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "$label не должен содержать userinfo"
        }
        return parsed
    }

    fun requireSameOriginHttps(url: String, expectedOrigin: HttpUrl, label: String): String {
        val parsed = requireHttpsOrigin(url, label)
        require(sameOrigin(parsed, expectedOrigin)) {
            "$label имеет недоверенный origin: ${parsed.originSummary()} (ожидался ${expectedOrigin.originSummary()})"
        }
        return url.trim()
    }

    fun requireMatchingIssuer(issuer: String, expectedServerUrl: HttpUrl): String {
        val parsed = requireHttpsOrigin(issuer, "issuer")
        require(parsed.query == null && parsed.fragment == null) {
            "issuer не должен содержать query или fragment"
        }
        require(sameOrigin(parsed, expectedServerUrl)) {
            "issuer имеет недоверенный origin: ${parsed.originSummary()} (ожидался ${expectedServerUrl.originSummary()})"
        }
        val issuerPath = parsed.encodedPath
        val expectedPath = expectedServerUrl.encodedPath
        require(issuerPath == expectedPath) {
            "issuer не совпадает с адресом сервера: путь '$issuerPath' вместо '$expectedPath'"
        }
        return issuer.trim()
    }

    fun isMetadataValid(metadata: OAuthServerMetadata, serverUrl: String): Boolean = runCatching {
        val expectedServer = requireHttpsOrigin(serverUrl, "serverUrl")
        requireMatchingIssuer(metadata.issuer, expectedServer)
        requireSameOriginHttps(metadata.tokenEndpoint, expectedServer, "token_endpoint")
        require(!metadata.deviceAuthorizationEndpoint.isNullOrBlank() || !metadata.authorizationEndpoint.isNullOrBlank()) {
            "Метаданные должны содержать authorization_endpoint или device_authorization_endpoint"
        }
        metadata.deviceAuthorizationEndpoint?.let {
            requireSameOriginHttps(it, expectedServer, "device_authorization_endpoint")
        }
        metadata.authorizationEndpoint?.let {
            requireSameOriginHttps(it, expectedServer, "authorization_endpoint")
        }
        metadata.registrationEndpoint?.let {
            requireSameOriginHttps(it, expectedServer, "registration_endpoint")
        }
        metadata.introspectionEndpoint?.let {
            requireSameOriginHttps(it, expectedServer, "introspection_endpoint")
        }
        metadata.revocationEndpoint?.let {
            requireSameOriginHttps(it, expectedServer, "revocation_endpoint")
        }
        true
    }.getOrDefault(false)

    fun isSameOriginHttps(url: HttpUrl, expectedOrigin: HttpUrl): Boolean =
        url.isHttps &&
            url.host.isNotBlank() &&
            url.username.isEmpty() &&
            url.password.isEmpty() &&
            sameOrigin(url, expectedOrigin)

    fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
        first.scheme == second.scheme &&
            first.host.equals(second.host, ignoreCase = true) &&
            first.port == second.port

    private fun HttpUrl.originSummary(): String = "$scheme://$host:$port"
}
