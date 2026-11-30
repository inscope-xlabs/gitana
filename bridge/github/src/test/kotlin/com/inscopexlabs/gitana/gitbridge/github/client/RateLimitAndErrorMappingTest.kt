package com.inscopexlabs.gitana.gitbridge.github.client

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimitAndErrorMappingTest {

    @Test
    fun statusesMapToCatalogueCodes() {
        val expected = mapOf(
            301 to ErrorCode.NOT_FOUND,
            400 to ErrorCode.VALIDATION_FAILED,
            401 to ErrorCode.AUTH_FAILED,
            403 to ErrorCode.FORBIDDEN,
            404 to ErrorCode.NOT_FOUND,
            409 to ErrorCode.CONFLICT,
            418 to ErrorCode.INTERNAL,
            422 to ErrorCode.CONFLICT,
            429 to ErrorCode.RATE_LIMITED,
            503 to ErrorCode.UPSTREAM_UNAVAILABLE,
        )
        expected.forEach { (status, code) ->
            assertEquals("HTTP $status", code, UpstreamErrorMapper.map(status, emptyMap()).code)
        }
    }

    @Test
    fun exhaustedQuotaOn403IsRateLimiting() {
        val headers = mapOf("x-ratelimit-remaining" to "0")
        assertEquals(ErrorCode.RATE_LIMITED, UpstreamErrorMapper.map(403, headers).code)
    }

    @Test
    fun retryAfterOnlyAcceptsNonNegativeSeconds() {
        assertEquals(3L, UpstreamErrorMapper.retryAfterSeconds(mapOf("retry-after" to " 3 ")))
        assertNull(UpstreamErrorMapper.retryAfterSeconds(mapOf("retry-after" to "-1")))
        assertNull(UpstreamErrorMapper.retryAfterSeconds(mapOf("retry-after" to "soon")))
    }

    @Test
    fun backoffGrowsAndIsCapped() {
        val handler = RateLimitHandler(random = { 1.0 })
        assertEquals(1_000L, handler.delayMillis(1))
        assertEquals(4_000L, handler.delayMillis(3))
        assertEquals(60_000L, handler.delayMillis(20))
        assertEquals(60_000L, handler.delayMillis(1, retryAfterSeconds = 3_600))
    }

    @Test
    fun attemptsAndDeadlineBoundRetries() {
        val handler = RateLimitHandler()
        assertTrue(handler.canRetry(4, deadlineMillis = 10, nowMillis = 0))
        assertFalse(handler.canRetry(5, deadlineMillis = 10, nowMillis = 0))
        assertFalse(handler.canRetry(1, deadlineMillis = 10, nowMillis = 10))
        assertTrue(handler.fitsDeadline(10, deadlineMillis = 10, nowMillis = 0))
        assertFalse(handler.fitsDeadline(11, deadlineMillis = 10, nowMillis = 0))
    }
}
