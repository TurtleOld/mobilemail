package com.mobilemail.notifications

import android.content.Intent
import com.mobilemail.domain.usecase.PublishPushNavigationFromIntentUseCase
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PushNotificationParserIntentTest {

    @Test
    fun fromIntent_parsesMessageTargetExtras() {
        val intent = Intent().apply {
            putExtra(PushNotificationParser.EXTRA_MESSAGE_ID, "m-123")
            putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, "acc-1")
            putExtra(PushNotificationParser.EXTRA_SERVER, "https://mail.example.com")
            putExtra(PushNotificationParser.EXTRA_EMAIL, "user@example.com")
        }

        val target = PushNotificationParser.fromIntent(intent)

        assertNotNull(target)
        assertEquals("m-123", target?.messageId)
        assertEquals("acc-1", target?.accountId)
        assertEquals("https://mail.example.com", target?.server)
        assertEquals("user@example.com", target?.email)
    }

    @Test
    fun fromIntent_returnsNullWhenMessageIdMissing() {
        val intent = Intent().apply {
            putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, "acc-1")
        }

        assertNull(PushNotificationParser.fromIntent(intent))
        assertNull(PushNotificationParser.fromIntent(null))
    }

    @Test
    fun fromTrustedIntent_rejectsForgedRawExtras() {
        val forged = Intent().apply {
            putExtra(PushNotificationParser.EXTRA_MESSAGE_ID, "m-forged")
            putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, "acc-victim")
            putExtra(PushNotificationParser.EXTRA_SERVER, "https://mail.example.com")
            putExtra(PushNotificationParser.EXTRA_EMAIL, "victim@example.com")
        }

        assertNull(PushNotificationParser.fromTrustedIntent(forged))
    }

    @Test
    fun fromTrustedIntent_acceptsValidOneTimeTokenAndRejectsReplay() {
        val target = PushMessageTarget(
            messageId = "m-trusted",
            server = "https://mail.example.com",
            email = "user@example.com",
            accountId = "acc-1",
        )
        val token = PushIntentTokenStore.issue(target, nowMillis = 1_000L)
        val intent = Intent().apply {
            putExtra(PushIntentTokenStore.EXTRA_TOKEN, token)
        }

        assertEquals(target, PushNotificationParser.fromTrustedIntent(intent, nowMillis = 1_100L))
        assertNull(PushNotificationParser.fromTrustedIntent(intent, nowMillis = 1_200L))
    }

    @Test
    fun publishUseCase_ignoresForgedRawExtrasAndPublishesTrustedTokenOnce() {
        PushNavigationStore.clear()
        try {
            val forged = Intent().apply {
                putExtra(PushNotificationParser.EXTRA_MESSAGE_ID, "m-forged")
                putExtra(PushNotificationParser.EXTRA_ACCOUNT_ID, "acc-victim")
                putExtra(PushNotificationParser.EXTRA_SERVER, "https://mail.example.com")
                putExtra(PushNotificationParser.EXTRA_EMAIL, "victim@example.com")
            }
            val useCase = PublishPushNavigationFromIntentUseCase()

            useCase(forged)

            assertNull(PushNavigationStore.pendingTarget.value)

            val target = PushMessageTarget(
                messageId = "m-trusted",
                server = "https://mail.example.com",
                email = "user@example.com",
                accountId = "acc-1"
            )
            val now = System.currentTimeMillis()
            val token = PushIntentTokenStore.issue(target, nowMillis = now)
            val trusted = Intent().apply {
                putExtra(PushIntentTokenStore.EXTRA_TOKEN, token)
            }

            useCase(trusted)

            assertEquals(target, PushNavigationStore.pendingTarget.value)
            assertTrue(PushNavigationStore.pendingTarget.value == target)

            PushNavigationStore.clear()
            useCase(trusted)

            assertNull(PushNavigationStore.pendingTarget.value)
        } finally {
            PushNavigationStore.clear()
        }
    }
}
