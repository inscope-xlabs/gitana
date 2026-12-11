package com.inscopexlabs.gitana.gitbridge.ui.audit

import com.inscopexlabs.gitana.gitbridge.contracts.audit.AuditEvent
import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuditViewModelTest {

    private class FakeAuditPort : AuditHistoryPort {
        val stored = mutableListOf(
            AuditEvent(
                timestampMillis = 1_700_000_000_000L,
                requestId = "req-audit-1",
                principalId = "local:client-1",
                transport = TransportKind.LOCALHOST,
                repo = "acme/widgets",
                operation = "write_file",
                branch = "agent/t1",
                path = "tasks/t1/doc.md",
                decision = "PERMIT",
                outcome = "SUCCEEDED",
                commitSha = "deadbeef01234567",
            ),
        )
        var failures = 0
        var throwOnList: Exception? = null
        var throwOnClear: Exception? = null

        override suspend fun listRecent(limit: Int): List<AuditEvent> {
            throwOnList?.let { throw it }
            return stored.take(limit)
        }

        override suspend fun clearAll(): Int {
            throwOnClear?.let { throw it }
            val count = stored.size
            stored.clear()
            return count
        }

        override fun failureCount(): Int = failures
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `initial refresh loads audit events and emitter failure count`() {
        val port = FakeAuditPort().apply { failures = 2 }
        val vm = AuditViewModel(port, Dispatchers.Main)

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals(1, state.events.size)
        assertEquals("req-audit-1", state.events.single().requestId)
        assertEquals(2, state.failureCount)
    }

    @Test
    fun `clearAll removes stored events and reports cleared count`() {
        val port = FakeAuditPort()
        val vm = AuditViewModel(port, Dispatchers.Main)

        vm.clearAll()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.events.isEmpty())
        assertEquals("Cleared 1 audit event(s).", state.statusMessage)
    }

    @Test
    fun `read and clear failures surface error messages cleanly while cancellation is not swallowed`() {
        val port = FakeAuditPort().apply { throwOnList = IllegalStateException("Room locked") }
        val vm = AuditViewModel(port, Dispatchers.Main)
        assertEquals("Room locked", vm.uiState.value.errorMessage)

        port.throwOnList = null
        port.throwOnClear = IllegalStateException("Delete blocked")
        vm.clearAll()
        assertEquals("Delete blocked", vm.uiState.value.errorMessage)

        port.throwOnList = CancellationException("scope cancelled")
        vm.refresh()
        // When CancellationException propagates out of coroutine, errorMessage is NOT populated.
        assertNull(vm.uiState.value.errorMessage)
    }
}
