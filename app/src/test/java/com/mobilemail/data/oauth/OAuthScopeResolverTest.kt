package com.mobilemail.data.oauth

import org.junit.Assert.assertEquals
import org.junit.Test

class OAuthScopeResolverTest {

    @Test
    fun `prefers Stalwart v1 oauth mail scope when advertised in scopes_supported`() {
        val scopes = OAuthScopeResolver.resolve(
            listOf(
                "openid",
                "offline_access",
                "urn:ietf:params:oauth:scope:mail",
                "urn:ietf:params:oauth:scope:contacts",
                "urn:ietf:params:oauth:scope:calendars"
            )
        )

        assertEquals(
            listOf("openid", "offline_access", "urn:ietf:params:oauth:scope:mail"),
            scopes
        )
    }

    @Test
    fun `uses advertised JMAP capability scopes when server advertises them`() {
        val scopes = OAuthScopeResolver.resolve(
            listOf(
                "urn:ietf:params:jmap:core",
                "urn:ietf:params:jmap:mail",
                "urn:ietf:params:jmap:submission",
                "offline_access"
            )
        )

        assertEquals(
            listOf(
                "offline_access",
                "urn:ietf:params:jmap:core",
                "urn:ietf:params:jmap:mail",
                "urn:ietf:params:jmap:submission"
            ),
            scopes
        )
    }

    @Test
    fun `matches custom mail scope when neither standard URN is present`() {
        val scopes = OAuthScopeResolver.resolve(listOf("openid", "mail:readwrite", "offline_access"))

        assertEquals(listOf("openid", "offline_access", "mail:readwrite"), scopes)
    }

    @Test
    fun `falls back to default scopes when scopes_supported is null or empty`() {
        assertEquals(DeviceFlowClient.DEFAULT_SCOPES, OAuthScopeResolver.resolve(null))
        assertEquals(DeviceFlowClient.DEFAULT_SCOPES, OAuthScopeResolver.resolve(emptyList()))
    }
}
