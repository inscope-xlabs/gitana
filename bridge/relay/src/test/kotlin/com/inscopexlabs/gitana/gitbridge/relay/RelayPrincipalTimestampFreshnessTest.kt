/**
 * E5 — Timestamp format and freshness.
 *
 * Plan reference: §10 "Deficiencies" bullet 2 (part 2 of 3).
 * Primary source: bridge/relay/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/relay/RelayPrincipalMapper.kt
 * Schema snapshot (`schemas/common.v1.json` + `schemas/relay-envelope.v1.json`):
 *   - Format: `^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$`
 *   - Freshness max age: 300s (`DV-RTB-RELAY-EXPIRY-S`) = 300,000 ms
 *   - Future skew tolerance: 60s (`CLOCK_SKEW_TOLERANCE_SECONDS`) = 60,000 ms
 */
package com.inscopexlabs.gitana.gitbridge.relay

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPrincipalTimestampFreshnessTest {

    private fun newMapperWithClock(nowMillis: Long): RelayPrincipalMapper =
        PrincipalTestFixtures.newMapper(clock = TestRelayClock(nowMillis))

    @Test
    fun `parseable timestamp in contract format is accepted`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)

        // Without fractional seconds
        val utcNoFraction = Instant.ofEpochMilli(nowMillis).toString()
        val first = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = utcNoFraction))
        assertTrue("Expected Mapped for $utcNoFraction, got $first", first is PrincipalMappingResult.Mapped)

        // With fractional seconds (permitted by `(\.[0-9]+)?Z$`)
        val utcWithFraction = Instant.ofEpochMilli(nowMillis - 1_234L).toString()
        val second = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = utcWithFraction))
        assertTrue("Expected Mapped for $utcWithFraction, got $second", second is PrincipalMappingResult.Mapped)
    }

    @Test
    fun `non-blank but non-parseable timestamp is refused`() {
        val mapper = newMapperWithClock(TestRelayClock.DEFAULT_NOW_MILLIS)
        val unparseable = listOf(
            "banana",
            "not-a-timestamp",
            "2026-02-30T12:00:00Z", // invalid calendar date fails Instant.parse
            "2026-13-01T00:00:00Z", // month 13
            "2026-01-01T25:00:00Z", // hour 25
        )
        unparseable.forEach { raw ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = raw))
            assertTrue("Expected Rejected for '$raw', got $result", result is PrincipalMappingResult.Rejected)
            assertEquals(
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `timestamp in wrong format is refused`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)
        val wrongSyntax = listOf(
            nowMillis.toString(),                 // epoch millis instead of RFC 3339 Z string
            "2023-11-14T22:13:20+00:00",          // numeric offset instead of 'Z'
            "2023-11-14T22:13:20+02:00",          // non-UTC offset
            "2023-11-14 22:13:20Z",               // space separator instead of 'T'
            "2023-11-14T22:13:20",                // missing Z
        )
        wrongSyntax.forEach { raw ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = raw))
            assertTrue("Expected Rejected for wrong syntax '$raw', got $result", result is PrincipalMappingResult.Rejected)
            assertEquals(
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `missing timestamp is refused`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val wireMapper = RelayEnvelopeMapper(
            clock = TestRelayClock(nowMillis),
            expectedDeviceId = EnvelopeTestFixtures.DEFAULT_DEVICE_ID,
        )
        val wireWithoutAssertedAt = PrincipalTestFixtures.requestFrameJson(
            assertionOverride = kotlinx.serialization.json.buildJsonObject {
                put("agent_id", kotlinx.serialization.json.JsonPrimitive(PrincipalTestFixtures.DEFAULT_AGENT_ID))
                put("asserted_by", kotlinx.serialization.json.JsonPrimitive("relay"))
            },
        )
        val result = wireMapper.parse(wireWithoutAssertedAt)
        assertTrue(result is RelayFrameResult.Rejected)
        assertEquals(RelayFrameRejection.MISSING_FIELD, (result as RelayFrameResult.Rejected).kind)
    }

    @Test
    fun `blank timestamp is refused`() {
        val mapper = newMapperWithClock(TestRelayClock.DEFAULT_NOW_MILLIS)
        listOf("", "   ", "\t").forEach { blank ->
            val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = blank))
            assertTrue("Expected Rejected for blank '$blank'", result is PrincipalMappingResult.Rejected)
            assertEquals(
                PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
                (result as PrincipalMappingResult.Rejected).kind,
            )
        }
    }

    @Test
    fun `timestamp exactly at freshness boundary is accepted`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)
        val exactBoundary = Instant.ofEpochMilli(nowMillis - RelayPrincipalMapper.DEFAULT_MAX_ASSERTION_AGE_MILLIS).toString()

        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = exactBoundary))
        assertTrue("Expected Mapped at exact 300s age boundary, got $result", result is PrincipalMappingResult.Mapped)
    }

    @Test
    fun `timestamp one millisecond past freshness window is refused`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)
        val oneMsPast = Instant.ofEpochMilli(nowMillis - RelayPrincipalMapper.DEFAULT_MAX_ASSERTION_AGE_MILLIS - 1L).toString()

        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = oneMsPast))
        assertTrue("Expected Rejected 1ms past 300s boundary, got $result", result is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            (result as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `timestamp far in the past is refused as stale`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)
        val oneHourOld = Instant.ofEpochMilli(nowMillis - 3_600_000L).toString()

        val result = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = oneHourOld))
        assertTrue("Expected Rejected for 1h stale assertion, got $result", result is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            (result as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `timestamp in the future within skew is accepted and beyond allowed skew is refused`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)

        // Within +60s clock skew tolerance
        val exactFutureBoundary = Instant.ofEpochMilli(nowMillis + RelayPrincipalMapper.DEFAULT_MAX_FUTURE_SKEW_MILLIS).toString()
        val allowed = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = exactFutureBoundary))
        assertTrue("Expected Mapped at +60s skew boundary, got $allowed", allowed is PrincipalMappingResult.Mapped)

        // +60s + 1ms beyond skew tolerance -> rejected
        val oneMsBeyondSkew = Instant.ofEpochMilli(nowMillis + RelayPrincipalMapper.DEFAULT_MAX_FUTURE_SKEW_MILLIS + 1L).toString()
        val rejected = mapper.mapFromAssertion(PrincipalTestFixtures.fakeAssertion(assertedAt = oneMsBeyondSkew))
        assertTrue("Expected Rejected beyond future skew, got $rejected", rejected is PrincipalMappingResult.Rejected)
        assertEquals(
            PrincipalMappingRejection.MALFORMED_ASSERTED_AT,
            (rejected as PrincipalMappingResult.Rejected).kind,
        )
    }

    @Test
    fun `privacy - freshness rejection does not echo the received timestamp`() {
        val nowMillis = TestRelayClock.DEFAULT_NOW_MILLIS
        val mapper = newMapperWithClock(nowMillis)
        val staleTs = Instant.ofEpochMilli(nowMillis - 3_600_000L).toString()
        val garbageTs = "banana_secret_ts_98765"

        listOf(staleTs, garbageTs).forEach { raw ->
            val rejected = mapper.mapFromAssertion(
                PrincipalTestFixtures.fakeAssertion(assertedAt = raw),
            ) as PrincipalMappingResult.Rejected
            assertNoSecretLeaks(
                rejected.reason + "|" + rejected.toString(),
                listOf(raw, PrincipalTestFixtures.DEFAULT_AGENT_ID),
            )
        }
    }
}
