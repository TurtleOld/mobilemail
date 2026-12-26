package com.mobilemail.domain.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultTest {

    @Test
    fun `runCatchingSuspend returns success value`() = runTest {
        val result = runCatchingSuspend { 42 }

        assertEquals(Result.Success(42), result)
    }

    @Test
    fun `runCatchingSuspend wraps ordinary failure in Error`() = runTest {
        val result = runCatchingSuspend<Int> { throw IllegalStateException("boom") }

        result as Result.Error
        assertTrue(result.exception is IllegalStateException)
        assertEquals("boom", result.exception.message)
    }

    @Test
    fun `runCatchingSuspend rethrows CancellationException`() = runTest {
        var rethrown: CancellationException? = null
        try {
            runCatchingSuspend<Int> { throw CancellationException("cancelled") }
        } catch (e: CancellationException) {
            rethrown = e
        }

        assertEquals("cancelled", rethrown?.message)
    }

    @Test
    fun `runCatchingSuspend rethrows timeout cancellation instead of wrapping it`() = runTest {
        var rethrown: CancellationException? = null
        try {
            runCatchingSuspend<Int> {
                withTimeout(1) { delay(100) }
                1
            }
        } catch (e: CancellationException) {
            rethrown = e
        }

        assertTrue(rethrown != null)
    }
}
