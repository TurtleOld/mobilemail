package com.mobilemail.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushNotificationIdentityTest {

    @Test
    fun `notification id is stable for same message id`() {
        val first = PushNotificationIdentity.idFor("message-42")
        val second = PushNotificationIdentity.idFor(" message-42 ")

        assertEquals(first, second)
        assertNotEquals(first, PushNotificationIdentity.idFor("message-43"))
    }

    @Test
    fun `tag uses trimmed account id and ignores blank values`() {
        assertEquals("acc-1", PushNotificationIdentity.tagFor(" acc-1 "))
        assertNull(PushNotificationIdentity.tagFor("   "))
        assertNull(PushNotificationIdentity.tagFor(null))
    }

    @Test
    fun `keysToCancel selects only active notifications of logged out account in this package`() {
        val active = listOf(
            ActivePushNotification("com.mobilemail", "acc-1", 11),
            ActivePushNotification("com.mobilemail", "acc-1", 12),
            ActivePushNotification("com.mobilemail", "acc-2", 21),
            ActivePushNotification("other.app", "acc-1", 31),
            ActivePushNotification("com.mobilemail", null, 41)
        )

        val keys = PushNotificationIdentity.keysToCancel(
            activeNotifications = active,
            packageName = "com.mobilemail",
            accountId = "acc-1"
        )

        assertEquals(listOf(11, 12), keys.map { it.id })
    }
}
