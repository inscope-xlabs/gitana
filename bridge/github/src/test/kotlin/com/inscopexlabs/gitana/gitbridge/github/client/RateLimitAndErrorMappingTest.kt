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
        assertTrue(handler.fitsDeadline(9, deadlineMillis = 10, nowMillis = 0))
        assertFalse(handler.fitsDeadline(11, deadlineMillis = 10, nowMillis = 0))
    }

    @Test
    fun aRetryLandingOnTheDeadlineDoesNotFit() {
        // A request has expired at its deadline (RTB-47).
        assertFalse(RateLimitHandler().fitsDeadline(10, deadlineMillis = 10, nowMillis = 0))
    }

    @Test
    fun anEnormousRetryAfterIsCappedAndDoesNotOverflow() {
        val handler = RateLimitHandler()
        for (seconds in listOf(61L, 9_223_372_036_854_776L, Long.MAX_VALUE)) {
            assertEquals("$seconds", 60_000L, handler.delayMillis(1, seconds))
        }
        assertEquals(60_000L, handler.delayMillis(1, retryAfterSeconds = 60))
        assertEquals(0L, handler.delayMillis(1, retryAfterSeconds = 0))
    }

    @Test
    fun jitterStaysInsideTheWindow() {
        assertEquals(0L, RateLimitHandler(random = { 0.0 }).delayMillis(3))
        assertEquals(2_000L, RateLimitHandler(random = { 0.5 }).delayMillis(3))
        assertEquals(60_000L, RateLimitHandler(random = { 99.0 }).delayMillis(20))
        assertEquals(0L, RateLimitHandler(random = { -1.0 }).delayMillis(1))
    }

    @Test
    fun rateLimitingNeedsA429OrA403WithRateLimitHeaders() {
        val retryAfter = mapOf("retry-after" to "1")
        assertTrue(UpstreamErrorMapper.isRateLimited(429, emptyMap()))
        assertTrue(UpstreamErrorMapper.isRateLimited(403, retryAfter))
        assertFalse(UpstreamErrorMapper.isRateLimited(403, mapOf("x-ratelimit-remaining" to "1")))
        assertFalse(UpstreamErrorMapper.isRateLimited(503, retryAfter))
        assertFalse(UpstreamErrorMapper.isRateLimited(409, mapOf("x-ratelimit-remaining" to "0")))
    }

    @Test
    fun conflictsAndUnmappedStatusesAreNotRetryable() {
        for (status in listOf(409, 422, 402, 418, 451)) {
            assertFalse("HTTP $status", UpstreamErrorMapper.map(status, emptyMap()).retryable)
        }
    }
}
