package com.mobilemail.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationPrivacyDefaultTest {

    @Test
    fun `defaults to private content when PIN is enabled and no explicit mode is stored`() {
        val mode = defaultNotificationPrivacyMode(
            storedModeName = null,
            legacyPrivacyEnabled = null,
            isPinEnabled = true,
        )

        assertEquals(NotificationPrivacyMode.PRIVATE_CONTENT, mode)
    }

    @Test
    fun `defaults to show details when PIN is disabled and no explicit mode is stored`() {
        val mode = defaultNotificationPrivacyMode(
            storedModeName = null,
            legacyPrivacyEnabled = null,
            isPinEnabled = false,
        )

        assertEquals(NotificationPrivacyMode.SHOW_DETAILS, mode)
    }

    @Test
    fun `respects explicit stored mode even when PIN is enabled`() {
        val mode = defaultNotificationPrivacyMode(
            storedModeName = NotificationPrivacyMode.SHOW_DETAILS.name,
            legacyPrivacyEnabled = false,
            isPinEnabled = true,
        )

        assertEquals(NotificationPrivacyMode.SHOW_DETAILS, mode)
    }

    @Test
    fun `honors legacy privacy flag when no mode name is stored`() {
        val mode = defaultNotificationPrivacyMode(
            storedModeName = null,
            legacyPrivacyEnabled = true,
            isPinEnabled = false,
        )

        assertEquals(NotificationPrivacyMode.PRIVATE_CONTENT, mode)
    }
}
