/**
 * E8 — Retry cache: bounds, lifetime, clearing, and fingerprint
 * canonicalization.
 *
 * Plan reference: §13 "Deficiencies" items 4 and 5;
 *                  §13 "Required tests" bullets 4 and 8.
 *
 * Two aspects of the same feature:
 *   A. Cache bounds — size limit, 90-second lifetime, clearing on expiry /
 *      revocation / session end
 *   B. Fingerprint canonicalization — method, path, query ordering,
 *      percent-encoding, duplicate params must be deterministic
 *
 * The retry contract: exact byte-identical retry within 90 seconds returns
 * the cached reply without re-execution. "Exact byte-identical" means the
 * fingerprint canonicalization must not over-collapse (return cache for a
 * DIFFERENT request) or under-collapse (miss cache for an IDENTICAL request).
 *
 * Depends on D-E8-3 (surface), D-E8-7 (fingerprint algorithm).
 */
package com.inscope.gitana.bridge.core.session

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class CapabilityRegistryRetryCacheTest {

    private fun newRegistryUnderTest(): FakeCapabilityRegistry =
        fail("TODO: newRegistryUnderTest helper — see D-E8-3")

    private fun newRegistryWithClock(_nowMillis: Long): FakeCapabilityRegistry =
        fail("TODO: newRegistryWithClock helper")

    private fun dispatchSpy(_registry: FakeCapabilityRegistry): DispatchSpy =
        fail("TODO: dispatchSpy helper")

    // ---------------------------------------------------------------
    // Cache hit — exact retry returns without re-execution
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `exact byte-identical retry within 90s returns cached reply`() = runTest {
        TODO("present; retry; assert dispatch count == 1; assert reply bytes equal")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `retry at 89 seconds returns cached reply`() = runTest {
        TODO("advance clock 89s; retry; assert cache hit")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `retry at exactly 90 seconds is accepted or refused per contract`() = runTest {
        TODO("record boundary operator from D-E8-7")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `retry at 91 seconds triggers LINK_REUSE, not cache return`() = runTest {
        TODO("assert cache miss after window")
    }

    // ---------------------------------------------------------------
    // Fingerprint canonicalization — identical requests must match
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `identical requests with reordered query params produce same fingerprint`() = runTest {
        TODO("assert ?a=1&b=2 and ?b=2&a=1 produce same fingerprint")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `identical requests with equivalent percent-encoding produce same fingerprint`() = runTest {
        TODO("assert ?a=%20 and ?a=+ produce same fingerprint if semantically equal")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `identical requests with duplicate params produce same fingerprint if both duplicate`() = runTest {
        TODO("?a=1&a=2 and ?a=1&a=2 produce same — but ?a=1&a=1 vs ?a=1 may differ")
    }

    // ---------------------------------------------------------------
    // Fingerprint canonicalization — different requests must NOT match
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `different method produces different fingerprint`() = runTest {
        TODO("GET vs POST")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `different path produces different fingerprint`() = runTest {
        TODO("/a vs /b")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `different query values produce different fingerprint`() = runTest {
        TODO("?a=1 vs ?a=2")
    }

    @Test @Ignore("E8: scaffold — depends on D-E8-7")
    fun `different duplicate-param order produces different fingerprint`() = runTest {
        TODO("?a=1&a=2 vs ?a=2&a=1 — record contract")
    }

    // ---------------------------------------------------------------
    // Cache bounds — size
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `cached reply size is bounded`() = runTest {
        TODO("dispatch a huge reply; assert cache stores truncated or refuses to cache; record behaviour")
    }

    @Test @Ignore("E8: scaffold")
    fun `cache entry count is bounded`() = runTest {
        TODO("present N distinct capabilities; assert cache does not grow unbounded")
    }

    // ---------------------------------------------------------------
    // Cache clearing
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `cache is cleared after 90 seconds`() = runTest {
        TODO("advance clock 91s; attempt cache read; assert miss")
    }

    @Test @Ignore("E8: scaffold")
    fun `cache is cleared on capability revocation`() = runTest {
        TODO("revoke; attempt cache read; assert miss")
    }

    @Test @Ignore("E8: scaffold")
    fun `cache is cleared on session end`() = runTest {
        TODO("end session; attempt cache read; assert miss")
    }

    @Test @Ignore("E8: scaffold")
    fun `cache is cleared on expiry`() = runTest {
        TODO("advance clock past capability lifetime; attempt read; assert miss")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E8: scaffold")
    fun `cached reply body is not logged and not persisted`() = runTest {
        TODO("capture logger; assert reply body absent")
    }
}