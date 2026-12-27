package com.inscopexlabs.gitana.rorg.access

import com.inscopexlabs.gitana.rorg.access.model.ACCESS_UNSUPPORTED_CODE
import com.inscopexlabs.gitana.rorg.access.model.AccessDeliveryOutcome
import com.inscopexlabs.gitana.rorg.access.model.AccessRoute
import com.inscopexlabs.gitana.rorg.access.model.AgentCapabilities
import com.inscopexlabs.gitana.rorg.access.model.AgentCapabilityClass
import com.inscopexlabs.gitana.rorg.access.model.DeferredConnectorAccessAdapter
import com.inscopexlabs.gitana.rorg.access.model.NO_VIABLE_PATH_CODE
import com.inscopexlabs.gitana.rorg.access.model.RouteResolution
import com.inscopexlabs.gitana.rorg.access.model.UnsupportedAccessReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for [AgentRouteSelector] and [DeferredConnectorAccessAdapter] (`P8.2`, `P8.4`):
 * Class A/B/C routing, fallback downgrade rules, `ACCESS_UNSUPPORTED` / `NO_VIABLE_PATH`
 * signalling, deferred snapshots, and deferred connector contract.
 */
class AgentRouteSelectorTest {

    private val selector = AgentRouteSelector()

    @Test
    fun `class A selects RORG_DIRECT with RORG_LINK and RORG_PASTE fallbacks and allows downgrade`() {
        val caps = AgentCapabilities(
            canSendHttpsHeaders = true,
            canOpenHttpsGetLinks = true,
            canAcceptPastedOrAttachedText = true,
            maxPasteBytes = 4096,
        )
        val primary = selector.resolve(caps) as RouteResolution.Selected
        assertEquals(AgentCapabilityClass.CLASS_A_SHELL, primary.agentClass)
        assertEquals(AccessRoute.RORG_DIRECT, primary.route)
        assertEquals(listOf(AccessRoute.RORG_LINK, AccessRoute.RORG_PASTE), primary.fallbackRoutes)

        val downgradeLink = selector.resolve(caps, requestedRoute = AccessRoute.RORG_LINK) as RouteResolution.Selected
        assertEquals(AccessRoute.RORG_LINK, downgradeLink.route)
        assertEquals(listOf(AccessRoute.RORG_PASTE), downgradeLink.fallbackRoutes)
        assertNotNull(downgradeLink.notice)

        val downgradePaste = selector.resolve(
            caps,
            requestedRoute = AccessRoute.RORG_PASTE,
            estimatedPasteBytes = 2048,
        ) as RouteResolution.Selected
        assertEquals(AccessRoute.RORG_PASTE, downgradePaste.route)
        assertTrue(downgradePaste.fallbackRoutes.isEmpty())
    }

    @Test
    fun `class B selects RORG_LINK with RORG_PASTE fallback and refuses RORG_DIRECT upgrade`() {
        val caps = AgentCapabilities(
            canSendHttpsHeaders = false,
            canOpenHttpsGetLinks = true,
            canAcceptPastedOrAttachedText = true,
        )
        val primary = selector.resolve(caps) as RouteResolution.Selected
        assertEquals(AgentCapabilityClass.CLASS_B_HTTPS_GET, primary.agentClass)
        assertEquals(AccessRoute.RORG_LINK, primary.route)
        assertEquals(listOf(AccessRoute.RORG_PASTE), primary.fallbackRoutes)

        val upgradeAttempt = selector.resolve(caps, requestedRoute = AccessRoute.RORG_DIRECT) as RouteResolution.Unsupported
        assertEquals(ACCESS_UNSUPPORTED_CODE, upgradeAttempt.code)
        assertEquals(UnsupportedAccessReason.NO_NETWORK, upgradeAttempt.reason)
    }

    @Test
    fun `class C uses RORG_PASTE only and enforces byte limit`() {
        val caps = AgentCapabilities(
            canSendHttpsHeaders = false,
            canOpenHttpsGetLinks = false,
            canAcceptPastedOrAttachedText = true,
            maxPasteBytes = 1024,
        )
        val ok = selector.resolve(caps, estimatedPasteBytes = 1024) as RouteResolution.Selected
        assertEquals(AgentCapabilityClass.CLASS_C_TEXT, ok.agentClass)
        assertEquals(AccessRoute.RORG_PASTE, ok.route)
        assertTrue(ok.fallbackRoutes.isEmpty())

        val tooLarge = selector.resolve(caps, estimatedPasteBytes = 1025) as RouteResolution.Unsupported
        assertEquals(ACCESS_UNSUPPORTED_CODE, tooLarge.code)
        assertEquals(UnsupportedAccessReason.PASTE_LIMIT_EXCEEDED, tooLarge.reason)

        val directAttempt = selector.resolve(caps, requestedRoute = AccessRoute.RORG_DIRECT) as RouteResolution.Unsupported
        assertEquals(ACCESS_UNSUPPORTED_CODE, directAttempt.code)
        assertEquals(UnsupportedAccessReason.NO_NETWORK, directAttempt.reason)

        val linkAttempt = selector.resolve(caps, requestedRoute = AccessRoute.RORG_LINK) as RouteResolution.Unsupported
        assertEquals(ACCESS_UNSUPPORTED_CODE, linkAttempt.code)
        assertEquals(UnsupportedAccessReason.NO_NETWORK, linkAttempt.reason)
    }

    @Test
    fun `signals NO_VIABLE_PATH and ACCESS_UNSUPPORTED for no network, gateway down, snapshot, and connector`() {
        val noneCaps = AgentCapabilities()
        val noNet = selector.resolve(noneCaps) as RouteResolution.Unsupported
        assertEquals(NO_VIABLE_PATH_CODE, noNet.code)
        assertEquals(UnsupportedAccessReason.NO_NETWORK, noNet.reason)

        val classACaps = AgentCapabilities(canSendHttpsHeaders = true, canAcceptPastedOrAttachedText = true)
        val gwDown = selector.resolve(classACaps, gatewayAvailable = false) as RouteResolution.Unsupported
        assertEquals(NO_VIABLE_PATH_CODE, gwDown.code)
        assertEquals(UnsupportedAccessReason.GATEWAY_UNAVAILABLE, gwDown.reason)

        val snapshot = selector.resolve(classACaps, snapshotRequested = true) as RouteResolution.Unsupported
        assertEquals(ACCESS_UNSUPPORTED_CODE, snapshot.code)
        assertEquals(UnsupportedAccessReason.SNAPSHOT_DEFERRED, snapshot.reason)

        val connector = selector.resolve(classACaps, requestedRoute = AccessRoute.CONNECTOR_MEDIATED) as RouteResolution.Unsupported
        assertEquals(NO_VIABLE_PATH_CODE, connector.code)
        assertEquals(UnsupportedAccessReason.CONNECTOR_DEFERRED, connector.reason)
    }

    @Test
    fun `deferred connector adapter reports unavailable and returns CONNECTOR_DEFERRED`() = runTest {
        val adapter = DeferredConnectorAccessAdapter()
        assertFalse(adapter.isAvailable)

        val info = adapter.getInfo("sess_1") as AccessDeliveryOutcome.Unsupported
        assertEquals(NO_VIABLE_PATH_CODE, info.code)
        assertEquals(UnsupportedAccessReason.CONNECTOR_DEFERRED, info.reason)

        val tree = adapter.listTree("sess_1", path = "src") as AccessDeliveryOutcome.Unsupported
        assertEquals(UnsupportedAccessReason.CONNECTOR_DEFERRED, tree.reason)

        val file = adapter.getFile("sess_1", path = "src/App.kt") as AccessDeliveryOutcome.Unsupported
        assertEquals(UnsupportedAccessReason.CONNECTOR_DEFERRED, file.reason)
    }
}
