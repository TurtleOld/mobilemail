package com.mobilemail.data.preferences

import com.mobilemail.data.oauth.OAuthServerMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OAuthMetadataCacheTest {

    private val origin = "https://mail.example.com"
    private val metadata = OAuthServerMetadata(
        issuer = origin,
        deviceAuthorizationEndpoint = "$origin/oauth/device",
        tokenEndpoint = "$origin/oauth/token",
        authorizationEndpoint = "$origin/oauth/auth",
        registrationEndpoint = null,
        introspectionEndpoint = null,
        revocationEndpoint = "$origin/oauth/revoke",
        grantTypesSupported = listOf("urn:ietf:params:oauth:grant-type:device_code", "refresh_token"),
        responseTypesSupported = listOf("code"),
        scopesSupported = listOf("openid", "email")
    )

    @Test
    fun `returns cached metadata when within TTL`() {
        val savedAt = 1_000_000L
        val json = serializeOAuthMetadata(metadata, cachedAtMillis = savedAt)

        val restored = deserializeOAuthMetadata(
            jsonStr = json,
            server = origin,
            nowMillis = savedAt + PreferencesManager.OAUTH_METADATA_TTL_MILLIS
        )

        assertNotNull(restored)
        assertEquals(metadata.tokenEndpoint, restored?.tokenEndpoint)
        assertEquals(metadata.deviceAuthorizationEndpoint, restored?.deviceAuthorizationEndpoint)
    }

    @Test
    fun `returns null when cached metadata exceeds TTL`() {
        val savedAt = 1_000_000L
        val json = serializeOAuthMetadata(metadata, cachedAtMillis = savedAt)

        val restored = deserializeOAuthMetadata(
            jsonStr = json,
            server = origin,
            nowMillis = savedAt + PreferencesManager.OAUTH_METADATA_TTL_MILLIS + 1L
        )

        assertNull(restored)
    }

    @Test
    fun `returns null when legacy cached metadata lacks cachedAt timestamp`() {
        val legacyJson = """
            {
              "issuer": "$origin",
              "deviceAuthorizationEndpoint": "$origin/oauth/device",
              "tokenEndpoint": "$origin/oauth/token"
            }
        """.trimIndent()

        val restored = deserializeOAuthMetadata(
            jsonStr = legacyJson,
            server = origin,
            nowMillis = 1_000_000L
        )

        assertNull(restored)
    }

    @Test
    fun `returns null when cached metadata origin does not match server`() {
        val savedAt = 1_000_000L
        val json = serializeOAuthMetadata(metadata, cachedAtMillis = savedAt)

        val restored = deserializeOAuthMetadata(
            jsonStr = json,
            server = "https://other.example.com",
            nowMillis = savedAt + 1_000L
        )

        assertNull(restored)
    }
}
