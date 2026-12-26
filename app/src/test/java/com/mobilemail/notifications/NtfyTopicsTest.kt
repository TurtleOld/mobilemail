package com.mobilemail.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyTopicsTest {

    @Test
    fun `forAccount and accountIdFromTopic are consistent`() {
        val topic = NtfyTopics.forAccount("acc-1")
        assertEquals("acc-1", NtfyTopics.accountIdFromTopic(topic))
    }

    @Test
    fun `accountIdFromTopic returns null for unrelated topic`() {
        assertNull(NtfyTopics.accountIdFromTopic("other-topic-format"))
    }

    @Test
    fun `isTopicAllowedForAccounts accepts only saved account topics`() {
        val savedTopic = NtfyTopics.forAccount("acc-1")
        val foreignTopic = NtfyTopics.forAccount("acc-foreign")

        assertTrue(NtfyTopics.isTopicAllowedForAccounts(savedTopic, listOf("acc-1", "acc-2")))
        assertFalse(NtfyTopics.isTopicAllowedForAccounts(foreignTopic, listOf("acc-1", "acc-2")))
        assertFalse(NtfyTopics.isTopicAllowedForAccounts("unrelated-topic", listOf("acc-1")))
        assertFalse(NtfyTopics.isTopicAllowedForAccounts(savedTopic, emptyList()))
    }
}
