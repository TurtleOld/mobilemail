package com.mobilemail.notifications

import com.mobilemail.domain.usecase.PublishPushNavigationFromIntentUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushIntentTokenStoreTest {

    @Test
    fun `token can be consumed once and replay is rejected`() {
        val target = PushMessageTarget(
            messageId = "m-123",
            server = "https://mail.example.com",
            email = "user@example.com",
            accountId = "acc-1",
        )
        val now = 1_000L
        val token = PushIntentTokenStore.issue(target, nowMillis = now)

        val first = PushIntentTokenStore.consume(token, nowMillis = now + 100L)
        val replay = PushIntentTokenStore.consume(token, nowMillis = now + 200L)

        assertEquals(target, first)
        assertNull(replay)
    }

    @Test
    fun `forged blank and expired tokens are rejected`() {
        val target = PushMessageTarget(messageId = "m-exp", accountId = "acc-1")
        val now = 10_000L
        val expiredToken = PushIntentTokenStore.issue(target, nowMillis = now)

        assertNull(PushIntentTokenStore.consume(null, nowMillis = now))
        assertNull(PushIntentTokenStore.consume("   ", nowMillis = now))
        assertNull(PushIntentTokenStore.consume("forged-token", nowMillis = now))
        assertNull(PushIntentTokenStore.consume(expiredToken, nowMillis = now + 3 * 60 * 1_000L))
    }

    @Test
    fun `publish use case ignores intent when extractor rejects forged extras`() {
        val published = mutableListOf<PushMessageTarget?>()
        val useCase = PublishPushNavigationFromIntentUseCase(
            extractTarget = { null },
            publishTarget = { published += it },
        )

        useCase(null)

        assertTrue(published.isEmpty())
    }

    @Test
    fun `publish use case forwards target when trusted token resolves`() {
        val target = PushMessageTarget(messageId = "m-trusted", accountId = "acc-1")
        val token = PushIntentTokenStore.issue(target, nowMillis = 5_000L)
        val published = mutableListOf<PushMessageTarget?>()
        val useCase = PublishPushNavigationFromIntentUseCase(
            extractTarget = { PushIntentTokenStore.consume(token, nowMillis = 5_100L) },
            publishTarget = { published += it },
        )

        useCase(null)
        useCase(null)

        assertEquals(listOf<PushMessageTarget?>(target), published)
    }

    @Test
    fun `fromTrustedExtras rejects missing or forged token and consumes valid token once`() {
        val target = PushMessageTarget(
            messageId = "m-extras",
            server = "https://mail.example.com",
            email = "user@example.com",
            accountId = "acc-1",
        )
        val now = 20_000L
        val token = PushIntentTokenStore.issue(target, nowMillis = now)

        assertNull(PushNotificationParser.fromTrustedExtras(token = null, nowMillis = now))
        assertNull(PushNotificationParser.fromTrustedExtras(token = "   ", nowMillis = now))
        assertNull(PushNotificationParser.fromTrustedExtras(token = "forged-token", nowMillis = now))
        assertEquals(target, PushNotificationParser.fromTrustedExtras(token = token, nowMillis = now + 100L))
        assertNull(PushNotificationParser.fromTrustedExtras(token = token, nowMillis = now + 200L))
    }
}
