// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/ChannelQualificationVerificationTest.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E9 Verification — Channel qualification, privacy, offline fail-fast, and
 * single-forward concurrency invariants (`XGN-30`, `XGN-20 §12`).
 */
class ChannelQualificationVerificationTest {

    private fun allPassingProbes(
        overrides: Map<String, ProbeObservation> = emptyMap(),
    ): List<ProbeObservation> {
        val base = mutableMapOf<String, ProbeObservation>()
        val ids = (1..28).map { n -> "PRB-%02d".format(n) }
        for (id in ids) {
            base[id] = ProbeObservation(id, ProbeResult.PASS)
        }
        base["PRB-05"] = ProbeObservation("PRB-05", ProbeResult.PASS, measured = mapOf("prompt_count" to "2"))
        base["PRB-06"] = ProbeObservation("PRB-06", ProbeResult.PASS, measured = mapOf("max_url_chars" to "900"))
        base["PRB-12"] = ProbeObservation(
            "PRB-12",
            ProbeResult.PASS,
            measured = mapOf("consumption" to "none", "execution" to "none"),
        )
        for ((id, obs) in overrides) {
            base[id] = obs
        }
        return ids.mapNotNull { base[it] }
    }

    @Test
    fun `no content query strings or capabilities are retained in notes or measured values`() {
        val service = ChannelQualificationService(clock = { 10_000L })
        val secretCap = "cap_AbCdEfGhIjKlMnOpQrStUv"
        val dirtyUrlNote = "Fetch failed on ?t=$secretCap&cmd=set&value=private_payload"
        val longContent = "line_of_repo_content_".repeat(30)

        val record = service.record(
            applicationId = "chat-app",
            plan = "pro",
            mode = "fetch",
            observations = listOf(
                ProbeObservation(
                    probeId = "PRB-01",
                    result = ProbeResult.FAIL,
                    measured = mapOf(
                        "raw_query" to "?cmd=commit&hash=$secretCap",
                        "cap" to secretCap,
                    ),
                    notes = "$dirtyUrlNote $longContent",
                ),
            ),
        )

        val stored = record.observations.single()
        assertFalse(stored.notes.contains(secretCap))
        assertFalse(stored.notes.contains("private_payload"))
        assertFalse(stored.notes.contains("cmd=set"))
        assertTrue(stored.notes.contains("[redacted-query]"))
        assertTrue(stored.notes.length <= 201) // MAX_NOTE_CHARS (200) + ellipsis

        val measuredJoined = stored.measured.values.joinToString("|")
        assertFalse(measuredJoined.contains(secretCap))
        assertFalse(measuredJoined.contains("cmd=commit"))
        assertTrue(measuredJoined.contains("[redacted-query]"))
    }

    @Test
    fun `offline fails fast on both probe recording and concurrent delivery claim`() {
        var offline = true
        val service = ChannelQualificationService(
            clock = { 20_000L },
            isOffline = { offline },
        )

        val recWithAllPass = service.record(
            applicationId = "chat-app",
            plan = "pro",
            mode = "fetch",
            observations = allPassingProbes(),
        )
        assertEquals(ChannelTier.NONE, recWithAllPass.applicationTier)
        assertFalse(recWithAllPass.implementationQualified)
        assertFalse(recWithAllPass.agentContentEnabled)
        assertTrue(recWithAllPass.observations.all { it.result == ProbeResult.INCONCLUSIVE })
        assertFalse(service.agentContentEnabled("chat-app", "pro", "fetch"))

        val emptyOffline = service.record("chat-app", "free", "fetch", emptyList())
        assertEquals("PRB-OFFLINE", emptyOffline.observations.single().probeId)
        assertEquals(ProbeResult.INCONCLUSIVE, emptyOffline.observations.single().result)
        assertFalse(emptyOffline.agentContentEnabled)

        val claim = service.claimDelivery("cap_AbCdEfGhIjKlMnOpQrStUv", "claim-1")
        assertTrue(claim is ConcurrentDeliveryResult.Reject)
        assertTrue((claim as ConcurrentDeliveryResult.Reject).reason.contains("offline"))

        // Coming back online later allows a fresh recording to qualify, while old offline claim never lingered.
        offline = false
        val postOnlineClaim = service.claimDelivery("cap_AbCdEfGhIjKlMnOpQrStUv", "claim-2")
        assertEquals(ConcurrentDeliveryResult.Forward("claim-2"), postOnlineClaim)
    }

    @Test
    fun `two or more concurrent deliveries forward strictly one and wrong claim cannot release`() {
        val service = ChannelQualificationService(clock = { 30_000L })
        val cap = "cap_ConcurrentTest12345678"
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val ready = CountDownLatch(threads)
            val go = CountDownLatch(1)
            val futures = (1..threads).map { idx ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        service.claimDelivery(cap, "claim-$idx")
                    },
                )
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()

            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            val forwards = results.filterIsInstance<ConcurrentDeliveryResult.Forward>()
            val rejects = results.filterIsInstance<ConcurrentDeliveryResult.Reject>()

            assertEquals(1, forwards.size)
            assertEquals(threads - 1, rejects.size)

            val winnerId = forwards.single().claimId
            // Idempotent re-claim with the same claimId still sees Forward.
            assertEquals(ConcurrentDeliveryResult.Forward(winnerId), service.claimDelivery(cap, winnerId))

            // Wrong claimId cannot release the winner's lock.
            service.releaseDelivery(cap, "wrong-claim-id")
            assertTrue(service.claimDelivery(cap, "late-challenger") is ConcurrentDeliveryResult.Reject)

            // Releasing with the winning claimId clears the lock for a new delivery.
            service.releaseDelivery(cap, winnerId)
            assertEquals(
                ConcurrentDeliveryResult.Forward("next-claim"),
                service.claimDelivery(cap, "next-claim"),
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `blank capability or blank claim id fails closed`() {
        val service = ChannelQualificationService()
        assertTrue(service.claimDelivery("", "claim-1") is ConcurrentDeliveryResult.Reject)
        assertTrue(service.claimDelivery("cap_AbCdEfGhIjKlMnOpQrStUv", "  ") is ConcurrentDeliveryResult.Reject)
    }

    @Test
    fun `XGN-30 decision matrix evaluates rules A1 through A6 deterministically`() {
        val service = ChannelQualificationService(clock = { 40_000L })

        // A1: PRB-01 or PRB-03 != PASS -> NONE
        val a1 = service.record(
            "app", "plan", "a1",
            allPassingProbes(mapOf("PRB-03" to ProbeObservation("PRB-03", ProbeResult.INCONCLUSIVE))),
        )
        assertEquals(ChannelTier.NONE, a1.applicationTier)
        assertFalse(a1.agentContentEnabled)

        // A2: PRB-12 execution != none -> NONE
        val a2 = service.record(
            "app", "plan", "a2",
            allPassingProbes(
                mapOf("PRB-12" to ProbeObservation("PRB-12", ProbeResult.PASS, mapOf("execution" to "mutated", "consumption" to "none"))),
            ),
        )
        assertEquals(ChannelTier.NONE, a2.applicationTier)
        assertFalse(a2.agentContentEnabled)

        // A3: PRB-12 consumption != none -> A
        val a3 = service.record(
            "app", "plan", "a3",
            allPassingProbes(
                mapOf("PRB-12" to ProbeObservation("PRB-12", ProbeResult.PASS, mapOf("execution" to "none", "consumption" to "consumed"))),
            ),
        )
        assertEquals(ChannelTier.A, a3.applicationTier)
        assertFalse(a3.agentContentEnabled)

        // A4: PRB-11 != PASS -> A
        val a4 = service.record(
            "app", "plan", "a4",
            allPassingProbes(mapOf("PRB-11" to ProbeObservation("PRB-11", ProbeResult.FAIL))),
        )
        assertEquals(ChannelTier.A, a4.applicationTier)
        assertFalse(a4.agentContentEnabled)

        // A5: PRB-05 prompt_count > 3 -> B
        val a5Prompt = service.record(
            "app", "plan", "a5p",
            allPassingProbes(mapOf("PRB-05" to ProbeObservation("PRB-05", ProbeResult.PASS, mapOf("prompt_count" to "4")))),
        )
        assertEquals(ChannelTier.B, a5Prompt.applicationTier)
        assertFalse(a5Prompt.agentContentEnabled)

        // A5: PRB-06 max_url_chars < 250 -> B
        val a5Url = service.record(
            "app", "plan", "a5u",
            allPassingProbes(mapOf("PRB-06" to ProbeObservation("PRB-06", ProbeResult.PASS, mapOf("max_url_chars" to "249")))),
        )
        assertEquals(ChannelTier.B, a5Url.applicationTier)
        assertFalse(a5Url.agentContentEnabled)

        // A5: PRB-09 != PASS -> B
        val a5Prb09 = service.record(
            "app", "plan", "a5_09",
            allPassingProbes(mapOf("PRB-09" to ProbeObservation("PRB-09", ProbeResult.INCONCLUSIVE))),
        )
        assertEquals(ChannelTier.B, a5Prb09.applicationTier)
        assertFalse(a5Prb09.agentContentEnabled)

        // A6 + B6: All passing -> Tier C and agentContentEnabled = true
        val c = service.record("app", "plan", "c", allPassingProbes())
        assertEquals(ChannelTier.C, c.applicationTier)
        assertTrue(c.implementationQualified)
        assertTrue(c.agentContentEnabled)
    }

    @Test
    fun `XGN-30 combination rule blocks Tier C agent content when any implementation probe B1 to B5 is not PASS`() {
        val service = ChannelQualificationService(clock = { 50_000L })
        val implIds = (13..28).map { n -> "PRB-%02d".format(n) }
        for (failingImpl in implIds) {
            val mode = "fail-$failingImpl"
            val rec = service.record(
                "app", "plan", mode,
                allPassingProbes(mapOf(failingImpl to ProbeObservation(failingImpl, ProbeResult.INCONCLUSIVE))),
            )
            assertEquals("Expected Tier C application tier for $failingImpl", ChannelTier.C, rec.applicationTier)
            assertFalse("Expected implementation unqualified for $failingImpl", rec.implementationQualified)
            assertFalse("Expected agentContentEnabled=false for $failingImpl", rec.agentContentEnabled)
            assertFalse(service.agentContentEnabled("app", "plan", mode))
        }
    }

    @Test
    fun `qualification records are scoped strictly to exact application plan and mode`() {
        var now = 1_000L
        val service = ChannelQualificationService(clock = { ++now })
        service.record("claude", "pro", "web-fetch", allPassingProbes())

        assertTrue(service.agentContentEnabled("claude", "pro", "web-fetch"))
        assertFalse(service.agentContentEnabled("claude", "free", "web-fetch"))
        assertFalse(service.agentContentEnabled("claude", "pro", "ios-app"))
        assertFalse(service.agentContentEnabled("other-app", "pro", "web-fetch"))

        service.record(
            "claude", "free", "web-fetch",
            allPassingProbes(mapOf("PRB-01" to ProbeObservation("PRB-01", ProbeResult.INCONCLUSIVE))),
        )
        val listed = service.listRecords()
        assertEquals(2, listed.size)
        assertNotNull(service.qualification("claude", "pro", "web-fetch"))
        assertEquals(ChannelTier.NONE, listed.first().applicationTier)
    }
}
