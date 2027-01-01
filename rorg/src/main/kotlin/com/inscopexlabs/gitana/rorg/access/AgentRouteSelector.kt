package com.inscopexlabs.gitana.rorg.access

import com.inscopexlabs.gitana.rorg.access.model.ACCESS_UNSUPPORTED_CODE
import com.inscopexlabs.gitana.rorg.access.model.AccessRoute
import com.inscopexlabs.gitana.rorg.access.model.AgentCapabilities
import com.inscopexlabs.gitana.rorg.access.model.AgentCapabilityClass
import com.inscopexlabs.gitana.rorg.access.model.NO_VIABLE_PATH_CODE
import com.inscopexlabs.gitana.rorg.access.model.RouteResolution
import com.inscopexlabs.gitana.rorg.access.model.UnsupportedAccessReason

/**
 * Deterministic route selector implementing the Phase 1/8 agent-class fallback matrix
 * (`P1.1` §7 & §7.1, `docs/agent-classes-and-routes.md`).
 *
 * Rules enforced:
 * - Class A (Shell): `RORG_DIRECT` -> fallback `RORG_LINK`, `RORG_PASTE`.
 * - Class B (HTTPS GET): `RORG_LINK` -> fallback `RORG_PASTE`.
 * - Class C (Text): `RORG_PASTE` only (never direct or link).
 * - Higher-capability agents may downgrade to a more restricted route with identical limits.
 * - Lower-capability agents cannot upgrade to a route they cannot execute.
 * - Connector-mediated access (`P8.2`) is deferred in v1.
 * - Repository snapshots (`P8.3`, `D-RORG-03` B, `ADD-RORG-002` §2) are deferred in v1.
 * - When no viable path exists, returns [RouteResolution.Unsupported] with a structured reason.
 */
class AgentRouteSelector {

    fun resolve(
        capabilities: AgentCapabilities,
        requestedRoute: AccessRoute? = null,
        gatewayAvailable: Boolean = true,
        snapshotRequested: Boolean = false,
        estimatedPasteBytes: Int? = null,
    ): RouteResolution {
        val agentClass = capabilities.effectiveClass()

        if (snapshotRequested) {
            return RouteResolution.Unsupported(
                code = ACCESS_UNSUPPORTED_CODE,
                reason = UnsupportedAccessReason.SNAPSHOT_DEFERRED,
                message = "Repository snapshots are deferred in RORG v1 (D-RORG-03). Use individual file or tree retrieval instead.",
            )
        }

        if (requestedRoute == AccessRoute.CONNECTOR_MEDIATED) {
            return RouteResolution.Unsupported(
                code = NO_VIABLE_PATH_CODE,
                reason = UnsupportedAccessReason.CONNECTOR_DEFERRED,
                message = "Connector-mediated access is deferred in RORG v1 (P8.2).",
            )
        }

        if (!gatewayAvailable) {
            return RouteResolution.Unsupported(
                code = NO_VIABLE_PATH_CODE,
                reason = UnsupportedAccessReason.GATEWAY_UNAVAILABLE,
                message = "No verified RORG gateway is available for this repository.",
            )
        }

        if (agentClass == AgentCapabilityClass.NONE) {
            return RouteResolution.Unsupported(
                code = NO_VIABLE_PATH_CODE,
                reason = UnsupportedAccessReason.NO_NETWORK,
                message = "Agent supports neither HTTPS retrieval nor pasted/attached text delivery.",
            )
        }

        val allowedRoutes = allowedRoutesFor(capabilities, agentClass)
        val chosen = requestedRoute ?: allowedRoutes.first()

        if (chosen !in allowedRoutes) {
            return RouteResolution.Unsupported(
                code = ACCESS_UNSUPPORTED_CODE,
                reason = UnsupportedAccessReason.NO_NETWORK,
                message = "Agent class $agentClass cannot use route ${chosen.wireValue}.",
            )
        }

        if (chosen == AccessRoute.RORG_PASTE &&
            estimatedPasteBytes != null &&
            estimatedPasteBytes > capabilities.maxPasteBytes
        ) {
            return RouteResolution.Unsupported(
                code = ACCESS_UNSUPPORTED_CODE,
                reason = UnsupportedAccessReason.PASTE_LIMIT_EXCEEDED,
                message = "Requested paste bundle ($estimatedPasteBytes bytes) exceeds limit (${capabilities.maxPasteBytes} bytes).",
            )
        }

        val fallbacks = allowedRoutes.dropWhile { it != chosen }.drop(1)
        val notice = when (chosen) {
            AccessRoute.RORG_LINK -> "D-RORG-12 applies: max 24-hour TTL (ADD-RORG-003), chat delivery only, never in a public README, revoke at task end."
            AccessRoute.RORG_PASTE -> "No token will be sent to the agent; Gitana fetches authorized files and frames them as untrusted data."
            else -> null
        }

        return RouteResolution.Selected(
            agentClass = agentClass,
            route = chosen,
            fallbackRoutes = fallbacks,
            notice = notice,
        )
    }

    private fun allowedRoutesFor(
        capabilities: AgentCapabilities,
        agentClass: AgentCapabilityClass,
    ): List<AccessRoute> = when (agentClass) {
        AgentCapabilityClass.CLASS_A_SHELL -> buildList {
            add(AccessRoute.RORG_DIRECT)
            add(AccessRoute.RORG_LINK)
            if (capabilities.canAcceptPastedOrAttachedText) {
                add(AccessRoute.RORG_PASTE)
            }
        }

        AgentCapabilityClass.CLASS_B_HTTPS_GET -> buildList {
            add(AccessRoute.RORG_LINK)
            if (capabilities.canAcceptPastedOrAttachedText) {
                add(AccessRoute.RORG_PASTE)
            }
        }

        AgentCapabilityClass.CLASS_C_TEXT -> listOf(AccessRoute.RORG_PASTE)
        AgentCapabilityClass.NONE -> emptyList()
    }
}
