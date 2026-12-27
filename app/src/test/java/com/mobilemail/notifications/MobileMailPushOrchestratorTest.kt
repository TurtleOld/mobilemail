package com.mobilemail.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileMailPushOrchestratorTest {

    @Test
    fun `resolvePendingPayloads uses topic fallback account id and skips malformed`() {
        val topic = NtfyTopicPattern.forAccount("acc-1")
        val envelopes = listOf(
            NtfyEnvelope(
                id = "1",
                event = "message",
                topic = topic,
                title = "Fallback title",
                message = """{"messageId":"m-1","subject":"Hello"}"""
            ),
            NtfyEnvelope(
                id = "2",
                event = "message",
                topic = topic,
                title = "Bad payload",
                message = """{"subject":"without id"}"""
            )
        )

        val resolved = MobileMailPushOrchestrator.resolvePendingPayloads(topic, envelopes)

        assertEquals(1, resolved.size)
        assertEquals("m-1", resolved.first().payload.target.messageId)
        assertEquals("acc-1", resolved.first().payload.target.accountId)
        assertEquals("Fallback title", resolved.first().fallbackTitle)
    }

    @Test
    fun `accountIdsForResubscribe trims filters blanks and deduplicates`() {
        val rawIds = listOf("acc-1", " acc-1 ", " ", "", "acc-2")

        val accountIds = MobileMailPushOrchestrator.accountIdsForResubscribe(rawIds)

        assertEquals(2, accountIds.size)
        assertTrue(accountIds.contains("acc-1"))
        assertTrue(accountIds.contains("acc-2"))
    }

    @Test
    fun `resolvePendingPayloads skips envelopes with mismatched topic or accountId`() {
        val topic = NtfyTopicPattern.forAccount("acc-1")
        val envelopes = listOf(
            NtfyEnvelope(
                id = "1",
                event = "message",
                topic = NtfyTopicPattern.forAccount("acc-other"),
                title = "Wrong topic",
                message = """{"messageId":"m-1","accountId":"acc-1"}"""
            ),
            NtfyEnvelope(
                id = "2",
                event = "message",
                topic = topic,
                title = "Wrong account",
                message = """{"messageId":"m-2","accountId":"acc-other"}"""
            ),
            NtfyEnvelope(
                id = "3",
                event = "message",
                topic = topic,
                title = "Valid",
                message = """{"messageId":"m-3","accountId":"acc-1"}"""
            )
        )

        val resolved = MobileMailPushOrchestrator.resolvePendingPayloads(topic, envelopes)

        assertEquals(listOf("m-3"), resolved.map { it.payload.target.messageId })
    }

    @Test
    fun `resolvePendingPayloads binds target server email and accountId to saved session`() {
        val topic = NtfyTopicPattern.forAccount("acc-1")
        val savedSession = com.mobilemail.data.preferences.SavedSession(
            server = "https://mail.example.com",
            email = "owner@example.com",
            accountId = "acc-1",
        )
        val envelopes = listOf(
            NtfyEnvelope(
                id = "1",
                event = "message",
                topic = topic,
                title = "Hello",
                message = """{"messageId":"m-10","accountId":"acc-1","server":"https://evil.example","email":"spoof@evil.example"}"""
            )
        )

        val resolved = MobileMailPushOrchestrator.resolvePendingPayloads(
            topic = topic,
            envelopes = envelopes,
            savedSession = savedSession,
        )

        assertEquals(1, resolved.size)
        val target = resolved.single().payload.target
        assertEquals("m-10", target.messageId)
        assertEquals("https://mail.example.com", target.server)
        assertEquals("owner@example.com", target.email)
        assertEquals("acc-1", target.accountId)
    }
}
