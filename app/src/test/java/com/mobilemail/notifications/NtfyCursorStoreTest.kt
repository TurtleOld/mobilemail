package com.mobilemail.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NtfyCursorStoreTest {
    // Fake only the SharedPreferences storage boundary; cursor key and cleanup rules run for real.
    private val preferences = InMemoryNtfyCursorPreferences()
    private val store = NtfyCursorStore(preferences)

    @Test
    fun `save and get use topic scoped cursor`() {
        val firstTopic = NtfyTopicPattern.forAccount("acc-1")
        val secondTopic = NtfyTopicPattern.forAccount("acc-2")

        store.save(firstTopic, "e-10")
        store.save(secondTopic, "e-20")

        assertEquals("e-10", store.get(firstTopic))
        assertEquals("e-20", store.get(secondTopic))
    }

    @Test
    fun `clear removes only selected account cursor`() {
        val firstTopic = NtfyTopicPattern.forAccount("acc-1")
        val secondTopic = NtfyTopicPattern.forAccount("acc-2")
        store.save(firstTopic, "e-10")
        store.save(secondTopic, "e-20")

        store.clear(firstTopic)

        assertNull(store.get(firstTopic))
        assertEquals("e-20", store.get(secondTopic))
    }

    @Test
    fun `clearAll removes every saved cursor`() {
        val firstTopic = NtfyTopicPattern.forAccount("acc-1")
        val secondTopic = NtfyTopicPattern.forAccount("acc-2")
        store.save(firstTopic, "e-10")
        store.save(secondTopic, "e-20")

        store.clearAll()

        assertNull(store.get(firstTopic))
        assertNull(store.get(secondTopic))
    }

    @Test
    fun `blank event id does not overwrite valid cursor`() {
        val topic = NtfyTopicPattern.forAccount("acc-1")
        store.save(topic, "e-10")

        store.save(topic, "   ")

        assertEquals("e-10", store.get(topic))
    }
}
