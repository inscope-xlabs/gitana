/**
 * E8 — Atomic consumption: concurrent presentations consume at most once with single-flight exact retries.
 */
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.ports.TestClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CapabilityRegistryAtomicConsumptionTest {

    // ---------------------------------------------------------------
    // Identical concurrent presents
    // ---------------------------------------------------------------

    @Test
    fun `two concurrent identical presents dispatch exactly once`() = runBlocking<Unit> {
        val clock = TestClock(1_000_000L)
        val logger = CapturingLogger()
        val registry = E8Fixture.newRegistryUnderTest(clock = clock, logger = logger.sink)
        val spy = DispatchSpy()
        val cap = registry.issue("ses_a", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val body = "STATE     DRAFT\nLAST      ok: new".toByteArray(Charsets.UTF_8)

        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_a", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                assertTrue(proceed.await(5, TimeUnit.SECONDS))
                spy.record("dispatch-1")
                CapabilityActionOutcome(value = body, consume = true, status = 200, replyBody = body)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_a", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                spy.record("unexpected-second-dispatch")
                CapabilityActionOutcome(value = "BAD".toByteArray(), consume = true, status = 200, replyBody = "BAD".toByteArray())
            }
        }
        Thread.sleep(40)
        proceed.countDown()

        val r1 = first.await()
        val r2 = second.await()
        assertEquals(1, spy.count.get())
        assertTrue(r1 is CapabilityExecuteResult.Executed)
        assertTrue(r2 is CapabilityExecuteResult.ExactRetry)
    }

    @Test
    fun `two concurrent identical presents return the same reply bytes`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_b", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val expectedBytes = "STATE     DRAFT\nLAST      ok: set".toByteArray(Charsets.UTF_8)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_b", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                CapabilityActionOutcome(expectedBytes, consume = true, status = 200, replyBody = expectedBytes)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute<ByteArray>(cap, "ses_b", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                error("Concurrent identical caller must not execute")
            }
        }
        Thread.sleep(40)
        release.countDown()

        val res1 = first.await() as CapabilityExecuteResult.Executed
        val res2 = second.await() as CapabilityExecuteResult.ExactRetry
        assertArrayEquals(expectedBytes, res1.value)
        assertArrayEquals(expectedBytes, res2.decision.body)
        assertEquals(200, res2.decision.status)
    }

    @Test
    fun `two concurrent identical presents do not return LINK_REUSE`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_c", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val reply = "CACHED_OK".toByteArray(Charsets.UTF_8)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_c", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                CapabilityActionOutcome(reply, consume = true, status = 200, replyBody = reply)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute<ByteArray>(cap, "ses_c", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                error("Second caller must wait for cached retry")
            }
        }
        Thread.sleep(40)
        release.countDown()

        val secondResult = second.await()
        assertFalse(secondResult is CapabilityExecuteResult.Refused)
        assertTrue(secondResult is CapabilityExecuteResult.ExactRetry)
        first.await()
    }

    // ---------------------------------------------------------------
    // Different-binding concurrent presents
    // ---------------------------------------------------------------

    @Test
    fun `two concurrent presents with different fingerprints one dispatches one refuses`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val spy = DispatchSpy()
        val cap = registry.issue("ses_d", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fpA = E8Fixture.retryFingerprint(rawQuery = "cmd=new&op=read_file&seq=1")
        val fpB = E8Fixture.retryFingerprint(rawQuery = "cmd=cancel&seq=1")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_d", "new", 1, E8Fixture.DEFAULT_NODE, fpA, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                spy.record("A")
                CapabilityActionOutcome("OK_A".toByteArray(), consume = true, status = 200, replyBody = "OK_A".toByteArray())
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_d", "cancel", 1, E8Fixture.DEFAULT_NODE, fpB, E8Fixture.DEFAULT_GRANT_DIGEST) {
                spy.record("B")
                CapabilityActionOutcome("OK_B".toByteArray(), consume = true, status = 200, replyBody = "OK_B".toByteArray())
            }
        }
        Thread.sleep(40)
        release.countDown()

        val r1 = first.await()
        val r2 = second.await()
        assertEquals(1, spy.count.get())
        assertTrue(r1 is CapabilityExecuteResult.Executed)
        assertTrue(r2 is CapabilityExecuteResult.Refused)
    }

    @Test
    fun `different-binding second present triggers LINK_REUSE not cache return`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val cap = registry.issue("ses_e", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fpA = E8Fixture.retryFingerprint(rawQuery = "cmd=new&op=read_file&seq=1")
        val fpB = E8Fixture.retryFingerprint(rawQuery = "cmd=cancel&seq=1")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_e", "new", 1, E8Fixture.DEFAULT_NODE, fpA, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                CapabilityActionOutcome("OK_A".toByteArray(), consume = true, status = 200, replyBody = "OK_A".toByteArray())
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute<ByteArray>(cap, "ses_e", "cancel", 1, E8Fixture.DEFAULT_NODE, fpB, E8Fixture.DEFAULT_GRANT_DIGEST) {
                error("Second request must not execute")
            }
        }
        Thread.sleep(40)
        release.countDown()
        first.await()

        val r2 = second.await() as CapabilityExecuteResult.Refused
        assertEquals(CapabilityDecisionKind.LINK_REUSE, r2.decision.kind)
        assertTrue(r2.decision.suspendSession)
    }

    // ---------------------------------------------------------------
    // Three-way concurrency
    // ---------------------------------------------------------------

    @Test
    fun `three concurrent identical presents dispatch exactly once`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val spy = DispatchSpy()
        val cap = registry.issue("ses_f", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fp = E8Fixture.retryFingerprint()
        val reply = "THREE_WAY_REPLY".toByteArray(Charsets.UTF_8)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_f", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                spy.record("dispatch")
                CapabilityActionOutcome(reply, consume = true, status = 200, replyBody = reply)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_f", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                spy.record("second")
                CapabilityActionOutcome(reply, consume = true, status = 200, replyBody = reply)
            }
        }
        val third = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_f", "new", 1, E8Fixture.DEFAULT_NODE, fp, E8Fixture.DEFAULT_GRANT_DIGEST) {
                spy.record("third")
                CapabilityActionOutcome(reply, consume = true, status = 200, replyBody = reply)
            }
        }
        Thread.sleep(50)
        release.countDown()

        val r1 = first.await() as CapabilityExecuteResult.Executed
        val r2 = second.await() as CapabilityExecuteResult.ExactRetry
        val r3 = third.await() as CapabilityExecuteResult.ExactRetry
        assertEquals(1, spy.count.get())
        assertArrayEquals(reply, r1.value)
        assertArrayEquals(reply, r2.decision.body)
        assertArrayEquals(reply, r3.decision.body)
    }

    // ---------------------------------------------------------------
    // Post-contention health
    // ---------------------------------------------------------------

    @Test
    fun `after contention a new capability works normally`() = runBlocking<Unit> {
        val registry = E8Fixture.newRegistryUnderTest()
        val capA = registry.issue("ses_g", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fpA = E8Fixture.retryFingerprint()
        val fpB = E8Fixture.retryFingerprint(rawQuery = "cmd=cancel&seq=1")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(capA, "ses_g", "new", 1, E8Fixture.DEFAULT_NODE, fpA, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                CapabilityActionOutcome("A".toByteArray(), consume = true, status = 200, replyBody = "A".toByteArray())
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val contended = async(Dispatchers.IO) {
            registry.presentAndExecute<ByteArray>(capA, "ses_g", "cancel", 1, E8Fixture.DEFAULT_NODE, fpB, E8Fixture.DEFAULT_GRANT_DIGEST) {
                error("Should not dispatch")
            }
        }
        Thread.sleep(40)
        release.countDown()
        first.await()
        assertTrue(contended.await() is CapabilityExecuteResult.Refused)

        val capB = registry.issue("ses_g", E8Fixture.DEFAULT_GRANT_DIGEST, "DRAFT", 2, E8Fixture.DEFAULT_COMMANDS)
        val fpNext = E8Fixture.retryFingerprint(rawQuery = "cmd=set&field=path&seq=2")
        val next = registry.presentAndExecute(capB, "ses_g", "set", 2, "DRAFT", fpNext, E8Fixture.DEFAULT_GRANT_DIGEST) {
            CapabilityActionOutcome("NEXT_OK".toByteArray(), consume = true, status = 200, replyBody = "NEXT_OK".toByteArray())
        }
        assertTrue(next is CapabilityExecuteResult.Executed)
        assertArrayEquals("NEXT_OK".toByteArray(), (next as CapabilityExecuteResult.Executed).value)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `contention does not leak capability value or reply bytes between concurrent calls`() = runBlocking<Unit> {
        val logger = CapturingLogger()
        val registry = E8Fixture.newRegistryUnderTest(logger = logger.sink)
        val cap = registry.issue("ses_h", E8Fixture.DEFAULT_GRANT_DIGEST, E8Fixture.DEFAULT_NODE, 1, E8Fixture.DEFAULT_COMMANDS)
        val fpA = E8Fixture.retryFingerprint(rawQuery = "cmd=new&op=read_file&seq=1")
        val fpB = E8Fixture.retryFingerprint(rawQuery = "cmd=cancel&seq=1")
        val secretReply = "SECRET_REPLY_MARKER_XYZ".toByteArray(Charsets.UTF_8)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = async(Dispatchers.IO) {
            registry.presentAndExecute(cap, "ses_h", "new", 1, E8Fixture.DEFAULT_NODE, fpA, E8Fixture.DEFAULT_GRANT_DIGEST) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                CapabilityActionOutcome(secretReply, consume = true, status = 200, replyBody = secretReply)
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) {
            registry.presentAndExecute<ByteArray>(cap, "ses_h", "cancel", 1, E8Fixture.DEFAULT_NODE, fpB, E8Fixture.DEFAULT_GRANT_DIGEST) {
                error("Should not dispatch")
            }
        }
        Thread.sleep(40)
        release.countDown()
        first.await()

        val refused = (second.await() as CapabilityExecuteResult.Refused).decision
        assertFalse(refused.reason.contains(cap))
        assertFalse(refused.reason.contains("SECRET_REPLY_MARKER_XYZ"))
        assertFalse(logger.lines.any { it.contains(cap) || it.contains("SECRET_REPLY_MARKER_XYZ") || it.contains("ses_h") })
    }
}
