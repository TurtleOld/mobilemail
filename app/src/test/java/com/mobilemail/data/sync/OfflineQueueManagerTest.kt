package com.mobilemail.data.sync

import com.mobilemail.data.jmap.JmapHttpException
import com.mobilemail.domain.common.Result
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OfflineQueueManagerTest {

    @Test
    fun `shouldQueue returns true for transient io errors`() {
        assertTrue(OfflineQueueManager.shouldQueue(IOException("timeout")))
    }

    @Test
    fun `shouldQueue returns false for non network errors`() {
        assertFalse(OfflineQueueManager.shouldQueue(IllegalStateException("bad state")))
    }

    @Test
    fun `shouldQueue treats transient HTTP statuses as retryable`() {
        listOf(408, 429, 500, 502, 503, 504).forEach { statusCode ->
            assertTrue(
                "HTTP $statusCode should be retryable",
                OfflineQueueManager.shouldQueue(JmapHttpException(statusCode, "JMAP request failed"))
            )
        }
    }

    @Test
    fun `shouldQueue treats client HTTP errors as permanent`() {
        listOf(400, 401, 403, 404, 409).forEach { statusCode ->
            assertFalse(
                "HTTP $statusCode must not be retryable",
                OfflineQueueManager.shouldQueue(JmapHttpException(statusCode, "JMAP request failed"))
            )
        }
    }

    @Test
    fun `resolveNextStatus retries HTTP 503 instead of failing permanently`() {
        val status = OfflineQueueManager.resolveNextStatus(
            operationType = OfflineQueueManager.TYPE_MOVE,
            nextAttemptCount = 1,
            error = JmapHttpException(503, "Сервис недоступен")
        )

        assertEquals(OfflineQueueManager.STATUS_FAILED, status)
    }

    @Test
    fun `manual retry of single operation resets attempt count for the next failure`() = runTest {
        val dao = FakePendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = OfflineQueueManager.TYPE_TOGGLE_STAR,
                    status = OfflineQueueManager.STATUS_PERMANENT_FAILED,
                    attemptCount = 4,
                    lastError = "старая ошибка"
                )
            )
        )

        OfflineQueueManager.retryOne(dao, id = 1, updatedAt = 100)

        assertEquals(OfflineQueueManager.STATUS_PENDING, dao.operation(1)?.status)
        assertEquals(0, dao.operation(1)?.attemptCount)
        assertNull(dao.operation(1)?.lastError)

        OfflineQueueManager.processOperations(dao, limit = 25) { _, _ ->
            Result.Error(IOException("временный сбой"))
        }

        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(1)?.status)
        assertEquals(1, dao.operation(1)?.attemptCount)
    }

    @Test
    fun `manual retry all resets attempt counts only for failed operations of account`() = runTest {
        val dao = FakePendingOperationDao(
            listOf(
                operation(
                    id = 1,
                    type = OfflineQueueManager.TYPE_SEND,
                    status = OfflineQueueManager.STATUS_FAILED,
                    attemptCount = 7,
                    lastError = "сбой"
                ),
                operation(
                    id = 2,
                    type = OfflineQueueManager.TYPE_DELETE,
                    status = OfflineQueueManager.STATUS_PERMANENT_FAILED,
                    attemptCount = 6,
                    lastError = "отказ"
                ),
                operation(
                    id = 3,
                    type = OfflineQueueManager.TYPE_SEND,
                    status = OfflineQueueManager.STATUS_PENDING,
                    attemptCount = 2
                ),
                operation(
                    id = 4,
                    type = OfflineQueueManager.TYPE_DELETE,
                    status = OfflineQueueManager.STATUS_FAILED,
                    attemptCount = 5
                ).copy(server = "https://other.example.com")
            )
        )

        OfflineQueueManager.retryAllFailed(dao, "https://example.com", "user@example.com", updatedAt = 200)

        assertEquals(0, dao.operation(1)?.attemptCount)
        assertEquals(OfflineQueueManager.STATUS_PENDING, dao.operation(1)?.status)
        assertEquals(0, dao.operation(2)?.attemptCount)
        assertEquals(OfflineQueueManager.STATUS_PENDING, dao.operation(2)?.status)
        assertEquals(2, dao.operation(3)?.attemptCount)
        assertEquals(5, dao.operation(4)?.attemptCount)
        assertEquals(OfflineQueueManager.STATUS_FAILED, dao.operation(4)?.status)
    }

    @Test
    fun `resolveNextStatus returns failed below retry limit for network errors`() {
        val status = OfflineQueueManager.resolveNextStatus(
            operationType = OfflineQueueManager.TYPE_MOVE,
            nextAttemptCount = 2,
            error = IOException("temporary")
        )

        assertEquals(OfflineQueueManager.STATUS_FAILED, status)
    }

    @Test
    fun `resolveNextStatus returns permanent_failed when retry limit reached`() {
        val status = OfflineQueueManager.resolveNextStatus(
            operationType = OfflineQueueManager.TYPE_TOGGLE_STAR,
            nextAttemptCount = 4,
            error = IOException("still failing")
        )

        assertEquals(OfflineQueueManager.STATUS_PERMANENT_FAILED, status)
    }

    @Test
    fun `resolveNextStatus returns unknown outcome for an unconfirmed send`() {
        val status = OfflineQueueManager.resolveNextStatus(
            operationType = OfflineQueueManager.TYPE_SEND,
            nextAttemptCount = 1,
            error = com.mobilemail.data.jmap.SendOutcomeUnknownException("response lost")
        )

        assertEquals(OfflineQueueManager.STATUS_UNKNOWN_OUTCOME, status)
    }

    @Test
    fun `resolveNextStatus returns permanent_failed for non queueable errors`() {
        val status = OfflineQueueManager.resolveNextStatus(
            operationType = OfflineQueueManager.TYPE_SEND,
            nextAttemptCount = 1,
            error = IllegalArgumentException("validation")
        )

        assertEquals(OfflineQueueManager.STATUS_PERMANENT_FAILED, status)
    }
}
