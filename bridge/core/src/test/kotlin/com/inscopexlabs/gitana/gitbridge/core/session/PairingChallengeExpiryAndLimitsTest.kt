package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6 — Challenge expiry, retry/guess limits, invalidation.
 */
class PairingChallengeExpiryAndLimitsTest {

    // ---------------------------------------------------------------
    // Expiry
    // ---------------------------------------------------------------

    @Test
    fun `challenge valid just before TTL is accepted`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(24_680))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        harness.clock.advance(harness.challengeTtlMillis - 1L)
        val result = harness.sessions.confirmPairing(created.session.id, challenge)

        assertTrue("Expected Updated just before TTL, got $result", result is SessionResult.Updated)
        assertEquals(SessionState.ACTIVE, (result as SessionResult.Updated).session.state)
    }

    @Test
    fun `challenge at exact TTL boundary is refused`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(24_680))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        harness.clock.advance(harness.challengeTtlMillis)
        val result = harness.sessions.confirmPairing(created.session.id, challenge)

        assertTrue("Expected Refused at exact TTL boundary (>=), got $result", result is SessionResult.Refused)
        assertEquals(ErrorCode.EXPIRED, (result as SessionResult.Refused).errorCode)
    }

    @Test
    fun `challenge just after TTL is refused`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(24_680))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        harness.clock.advance(harness.challengeTtlMillis + 1L)
        val result = harness.sessions.confirmPairing(created.session.id, challenge)

        assertTrue("Expected Refused after TTL, got $result", result is SessionResult.Refused)
        assertEquals(ErrorCode.EXPIRED, (result as SessionResult.Refused).errorCode)
    }

    @Test
    fun `challenge expiry transitions state per contract`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(11_223))
        val created = harness.createAwaitingSession()

        harness.clock.advance(harness.challengeTtlMillis + 1L)
        val current = harness.sessions.current(created.session.id)

        assertTrue(current is SessionResult.Updated)
        assertEquals(SessionState.EXPIRED, (current as SessionResult.Updated).session.state)
    }

    @Test
    fun `expired challenge is not present in operator surface`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(11_223))
        val created = harness.createAwaitingSession()
        assertNotNull(harness.sessions.pairingChallengeForOperator(created.session.id))

        harness.clock.advance(harness.challengeTtlMillis)
        assertNull(harness.sessions.pairingChallengeForOperator(created.session.id))
        assertNull(harness.repository.find(created.session.id)?.pairingChallenge)
    }

    // ---------------------------------------------------------------
    // Retry / guess limits
    // ---------------------------------------------------------------

    @Test
    fun `N-1 wrong guesses leave challenge valid`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()

        repeat(harness.maxPairingAttempts - 1) { attempt ->
            val guess = (attempt + 100_000).toString()
            val res = harness.sessions.confirmPairing(created.session.id, guess)
            assertTrue(res is SessionResult.Refused)
            assertEquals(ErrorCode.VALIDATION_FAILED, (res as SessionResult.Refused).errorCode)
        }

        assertEquals("065432", harness.sessions.pairingChallengeForOperator(created.session.id))
        assertEquals(SessionState.AWAITING_PIN, harness.repository.find(created.session.id)?.session?.state)
    }

    @Test
    fun `Nth wrong guess invalidates the challenge`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()

        repeat(harness.maxPairingAttempts - 1) {
            harness.sessions.confirmPairing(created.session.id, "000001")
        }
        val nth = harness.sessions.confirmPairing(created.session.id, "000002")

        assertTrue("Expected Refused on Nth wrong guess, got $nth", nth is SessionResult.Refused)
        assertEquals(ErrorCode.SESSION_SUSPENDED, (nth as SessionResult.Refused).errorCode)
        assertNull(harness.sessions.pairingChallengeForOperator(created.session.id))
        assertTrue(harness.repository.find(created.session.id)?.challengeInvalidated == true)
    }

    @Test
    fun `correct guess on the final allowed attempt succeeds`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        repeat(harness.maxPairingAttempts - 1) {
            val wrong = harness.sessions.confirmPairing(created.session.id, "999999")
            assertTrue(wrong is SessionResult.Refused)
        }

        val finalAttempt = harness.sessions.confirmPairing(created.session.id, challenge)
        assertTrue("Expected success on final allowed attempt, got $finalAttempt", finalAttempt is SessionResult.Updated)
        assertEquals(SessionState.ACTIVE, (finalAttempt as SessionResult.Updated).session.state)
    }

    @Test
    fun `invalidation transitions state per contract`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()

        repeat(harness.maxPairingAttempts) {
            harness.sessions.confirmPairing(created.session.id, "000000")
        }

        val record = harness.repository.find(created.session.id)!!
        assertEquals(SessionState.SUSPENDED, record.session.state)
    }

    @Test
    fun `invalidation alerts operator`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()

        repeat(harness.maxPairingAttempts) {
            harness.sessions.confirmPairing(created.session.id, "000000")
        }

        assertEquals(1, harness.alerts.size)
        assertEquals(created.session.id, harness.alerts.first().sessionId)
        assertEquals(PairingInvalidationReason.MAX_ATTEMPTS_EXCEEDED, harness.alerts.first().reason)
    }

    @Test
    fun `wrong guesses do not extend the expiry window`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(65_432))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!
        val originalExpiry = harness.repository.find(created.session.id)!!.challengeExpiresAtMillis

        harness.clock.advance(harness.challengeTtlMillis / 2)
        val wrong = harness.sessions.confirmPairing(created.session.id, "111111")
        assertTrue(wrong is SessionResult.Refused)
        assertEquals(originalExpiry, harness.repository.find(created.session.id)!!.challengeExpiresAtMillis)

        harness.clock.advance(harness.challengeTtlMillis - harness.challengeTtlMillis / 2 + 1L)
        val afterTtl = harness.sessions.confirmPairing(created.session.id, challenge)
        assertTrue(afterTtl is SessionResult.Refused)
        assertEquals(ErrorCode.EXPIRED, (afterTtl as SessionResult.Refused).errorCode)
    }

    @Test
    fun `attempt counter is per-challenge, not per-session`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(12_345, 54_321))
        val created = harness.createAwaitingSession()

        repeat(harness.maxPairingAttempts) {
            harness.sessions.confirmPairing(created.session.id, "000000")
        }
        assertEquals(SessionState.SUSPENDED, harness.repository.find(created.session.id)!!.session.state)

        val reissued = harness.sessions.reissuePairingChallenge(created.session.id)
        assertTrue("Expected reissued challenge, got $reissued", reissued is SessionResult.Updated)
        assertEquals(SessionState.AWAITING_PIN, (reissued as SessionResult.Updated).session.state)
        assertEquals(0, harness.repository.find(created.session.id)!!.challengeAttemptsUsed)

        val newChallenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!
        assertNotEquals("012345", newChallenge)
        assertEquals("054321", newChallenge)

        // Fresh challenge accepts N-1 wrong guesses + correct final guess.
        repeat(harness.maxPairingAttempts - 1) {
            val res = harness.sessions.confirmPairing(created.session.id, "000000")
            assertEquals(ErrorCode.VALIDATION_FAILED, (res as SessionResult.Refused).errorCode)
        }
        val confirmed = harness.sessions.confirmPairing(created.session.id, newChallenge)
        assertTrue(confirmed is SessionResult.Updated)
        assertEquals(SessionState.ACTIVE, (confirmed as SessionResult.Updated).session.state)
    }

    @Test
    fun `privacy - guess failure reason does not reveal the correct challenge`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(48_291))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!

        val failure = harness.sessions.confirmPairing(created.session.id, "777777") as SessionResult.Refused
        assertFalse("Reason leaked expected challenge", failure.reason.contains(challenge))
        assertFalse("Reason echoed candidate guess", failure.reason.contains("777777"))
    }

    @Test
    fun `privacy - wrong-guess attempts are not logged with the supplied value`() = runTest {
        val harness = E6SessionHarness(scriptedRandomInts = listOf(48_291))
        val created = harness.createAwaitingSession()
        val challenge = harness.sessions.pairingChallengeForOperator(created.session.id)!!
        val guessed = "918273"

        harness.sessions.confirmPairing(created.session.id, guessed)

        assertTrue(harness.logger.lines.isNotEmpty())
        harness.logger.lines.forEach { logLine ->
            assertFalse("Supplied guess value leaked into logs: $logLine", logLine.contains(guessed))
            assertFalse("Actual challenge leaked into logs: $logLine", logLine.contains(challenge))
        }
    }
}
