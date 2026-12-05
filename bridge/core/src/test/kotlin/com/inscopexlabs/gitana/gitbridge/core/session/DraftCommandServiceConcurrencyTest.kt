package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * E7 — Per-session serialization: concurrent same-session commands cannot
 * both succeed on the same seq, corrupt draft state, or violate budgets.
 */
class DraftCommandServiceConcurrencyTest {

    // ---------------------------------------------------------------
    // Concurrent mutations
    // ---------------------------------------------------------------

    @Test
    fun `two concurrent set commands yield exactly one accepted`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val f1 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/one.md")
            })
            val f2 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/two.md")
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            val results = listOf(f1.get(5, TimeUnit.SECONDS), f2.get(5, TimeUnit.SECONDS))

            assertEquals(1, results.count { it is CommandResult.Accepted })
            assertEquals(1, results.count { it is CommandResult.Refused })
            assertEquals(3, service.nextSeq(session.id))
            val finalPath = (service.currentDraft(session.id)?.get("path") as DraftFieldValue.Scalar).value
            assertTrue(finalPath == "$DIRECTORY/one.md" || finalPath == "$DIRECTORY/two.md")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `two concurrent append commands do not corrupt draft bytes`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val payloadA = "AAAA".repeat(128)
        val payloadB = "BBBB".repeat(128)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val f1 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = payloadA)
            })
            val f2 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "append", seq = 2, field = "content", enc = "text", data = payloadB)
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            val results = listOf(f1.get(5, TimeUnit.SECONDS), f2.get(5, TimeUnit.SECONDS))

            assertEquals(1, results.count { it is CommandResult.Accepted })
            assertEquals(1, results.count { it is CommandResult.Refused })
            val stored = (service.currentDraft(session.id)?.get("content") as DraftFieldValue.Parts).concatenated().toString(Charsets.UTF_8)
            assertTrue(stored == payloadA || stored == payloadB)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `two concurrent new commands yield exactly one open draft`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()

        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val f1 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
            })
            val f2 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "new", seq = 1, op = ToolOperation.READ_FILE.wireName)
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            val results = listOf(f1.get(5, TimeUnit.SECONDS), f2.get(5, TimeUnit.SECONDS))

            assertEquals(1, results.count { it is CommandResult.Accepted })
            assertEquals(1, results.count { it is CommandResult.Refused })
            assertNotNull(service.currentDraft(session.id))
            assertEquals(2, service.nextSeq(session.id))
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------------------------------------------------------------
    // Sequence integrity under concurrency
    // ---------------------------------------------------------------

    @Test
    fun `sequence advances exactly once per accepted command, never twice`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val rounds = 25
        val contendersPerRound = 4
        val pool = Executors.newFixedThreadPool(contendersPerRound)
        try {
            var acceptedCount = 1 // initial `new`
            repeat(rounds) { round ->
                val expectedSeq = service.nextSeq(session.id)
                val ready = CountDownLatch(contendersPerRound)
                val go = CountDownLatch(1)
                val futures = (0 until contendersPerRound).map { idx ->
                    pool.submit(Callable {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        service.handle(
                            session,
                            command = "set",
                            seq = expectedSeq,
                            field = "message",
                            value = "r$round-t$idx",
                        )
                    })
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                go.countDown()
                val outcomes = futures.map { it.get(5, TimeUnit.SECONDS) }
                val roundAccepted = outcomes.count { it is CommandResult.Accepted }
                assertEquals(1, roundAccepted)
                acceptedCount += roundAccepted
            }
            assertEquals(acceptedCount, service.commandsAccepted(session.id))
            assertEquals(acceptedCount + 1, service.nextSeq(session.id))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sequence does not skip or duplicate under contention`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val observedNextSeqs = CopyOnWriteArrayList<Int>()
        val rounds = 20
        val pool = Executors.newFixedThreadPool(3)
        try {
            repeat(rounds) { round ->
                val seq = service.nextSeq(session.id)
                val ready = CountDownLatch(3)
                val go = CountDownLatch(1)
                val futures = (0 until 3).map { idx ->
                    pool.submit(Callable {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        service.handle(
                            session,
                            command = "set",
                            seq = seq,
                            field = "path",
                            value = "$DIRECTORY/f_${round}_$idx.md",
                        )
                    })
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                go.countDown()
                futures.map { it.get(5, TimeUnit.SECONDS) }.forEach { res ->
                    if (res is CommandResult.Accepted) {
                        observedNextSeqs += res.nextSeq
                    }
                }
            }
            assertEquals((3..(rounds + 2)).toList(), observedNextSeqs)
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------------------------------------------------------------
    // Budget integrity under concurrency
    // ---------------------------------------------------------------

    @Test
    fun `budget is never exceeded under concurrent commands`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        // Advance to 509 accepted commands, leaving 3 slots out of 512, then contend heavily across remaining turns.
        repeat(508) { idx ->
            val r = service.handle(session, command = "set", seq = idx + 2, field = "message", value = "m$idx")
            assertTrue(r is CommandResult.Accepted)
        }
        assertEquals(3, service.remainingBudget(session.id))

        val pool = Executors.newFixedThreadPool(4)
        var extraAccepted = 0
        var lastRoundRefused = 0
        try {
            // Execute 4 contended rounds (attempting > remaining 3 slots).
            repeat(4) { round ->
                val seq = service.nextSeq(session.id)
                val ready = CountDownLatch(4)
                val go = CountDownLatch(1)
                val futures = (0 until 4).map { idx ->
                    pool.submit(Callable {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        service.handle(
                            session,
                            command = "set",
                            seq = seq,
                            field = "message",
                            value = "tail-$round-$idx",
                        )
                    })
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                go.countDown()
                val outcomes = futures.map { it.get(5, TimeUnit.SECONDS) }
                extraAccepted += outcomes.count { it is CommandResult.Accepted }
                if (round == 3) {
                    lastRoundRefused = outcomes.count { it is CommandResult.Refused }
                }
            }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(3, extraAccepted)
        assertEquals(4, lastRoundRefused)
        assertEquals(SessionDraft.MAX_COMMANDS_PER_SESSION, service.commandsAccepted(session.id))
        assertEquals(0, service.remainingBudget(session.id))
    }

    // ---------------------------------------------------------------
    // Cross-session independence
    // ---------------------------------------------------------------

    @Test
    fun `concurrent commands on different sessions do not contend`() = runTest {
        val sessionCount = 8
        val sessions = (1..sessionCount).map { idx -> E7Fixture.fakeSession(sessionId = "ses_indep_$idx") }
        val service = E7Fixture.newServiceUnderTest()
        val pool = Executors.newFixedThreadPool(sessionCount)
        try {
            val ready = CountDownLatch(sessionCount)
            val go = CountDownLatch(1)
            val futures = sessions.map { sess ->
                pool.submit(Callable {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    val r1 = service.handle(sess, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
                    val r2 = service.handle(sess, command = "set", seq = 2, field = "path", value = "$DIRECTORY/${sess.id}.md")
                    r1 is CommandResult.Accepted && r2 is CommandResult.Accepted
                })
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(futures.all { it.get(5, TimeUnit.SECONDS) })
            sessions.forEach { sess ->
                assertEquals(3, service.nextSeq(sess.id))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------------------------------------------------------------
    // Post-contention health
    // ---------------------------------------------------------------

    @Test
    fun `after contention, a sequential command succeeds`() = runTest {
        val dispatcher = RecordingCommitDispatcher()
        val service = E7Fixture.newServiceUnderTest(
            targetStatePort = FakeTargetStatePort(),
            commitDispatcher = dispatcher,
        )
        val session = E7Fixture.fakeSession()
        service.handle(session, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)

        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val f1 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/a.md")
            })
            val f2 = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(session, command = "set", seq = 2, field = "path", value = "$DIRECTORY/b.md")
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            f1.get(5, TimeUnit.SECONDS)
            f2.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        val appendRes = service.handle(
            session,
            command = "append",
            seq = service.nextSeq(session.id),
            field = "content",
            enc = "text",
            data = "after-contention",
        )
        assertTrue(appendRes is CommandResult.Accepted)
        val preview = service.handle(session, command = "preview", seq = service.nextSeq(session.id)) as CommandResult.Accepted
        assertTrue(
            service.handle(
                session,
                command = "commit",
                seq = service.nextSeq(session.id),
                hash = preview.previewDigest,
            ) is CommandResult.Accepted,
        )
        assertEquals(1, dispatcher.dispatchCount)
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `contention does not leak draft bytes between sessions`() = runTest {
        val service = E7Fixture.newServiceUnderTest()
        val sessionA = E7Fixture.fakeSession(sessionId = "ses_alpha")
        val sessionB = E7Fixture.fakeSession(sessionId = "ses_beta")
        val secretA = "ALPHA_SECRET_PAYLOAD_111"
        val secretB = "BETA_SECRET_PAYLOAD_222"

        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val fA = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(sessionA, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
                service.handle(sessionA, command = "append", seq = 2, field = "content", enc = "text", data = secretA)
                service.handle(sessionA, command = "status")
            })
            val fB = pool.submit(Callable {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                service.handle(sessionB, command = "new", seq = 1, op = ToolOperation.WRITE_FILE.wireName)
                service.handle(sessionB, command = "append", seq = 2, field = "content", enc = "text", data = secretB)
                service.handle(sessionB, command = "status")
            })
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            val resA = fA.get(5, TimeUnit.SECONDS) as CommandResult.Accepted
            val resB = fB.get(5, TimeUnit.SECONDS) as CommandResult.Accepted
            assertFalse(resA.panelHint.contains(secretB))
            assertFalse(resB.panelHint.contains(secretA))
            val contentA = (service.currentDraft(sessionA.id)?.get("content") as DraftFieldValue.Parts).concatenated().toString(Charsets.UTF_8)
            val contentB = (service.currentDraft(sessionB.id)?.get("content") as DraftFieldValue.Parts).concatenated().toString(Charsets.UTF_8)
            assertEquals(secretA, contentA)
            assertEquals(secretB, contentB)
        } finally {
            pool.shutdownNow()
        }
    }
}
