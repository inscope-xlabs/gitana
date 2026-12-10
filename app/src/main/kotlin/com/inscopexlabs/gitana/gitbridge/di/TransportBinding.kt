package com.inscopexlabs.gitana.gitbridge.di

import com.inscopexlabs.gitana.gitbridge.contracts.authz.TransportKind
import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyConfig
import com.inscopexlabs.gitana.gitbridge.core.policy.PolicyEngine
import com.inscopexlabs.gitana.gitbridge.core.session.SessionAccessGate

/**
 * The objects one agent transport is built from (plan task F1).
 *
 * Standard 1 – Stage 1: names everything a transport needs to turn an authenticated agent call
 *                       into a request: the bridge, the access gate, the policy engine and the
 *                       live policy source.
 * Standard 1 – Stage 2: a plain holder with no behaviour. [BridgeGraph] builds every binding from
 *                       the same members, so a transport cannot carry a policy graph of its own.
 * Standard 1 – Stage 3: the policy source is a supplier, not a copy, so a policy change made
 *                       through [BridgeGraph.savePolicyConfig] is seen by every transport on its
 *                       next request, and a failed load fails closed for all of them.
 * Standard 2 – Stage 4: Immutable value holder with no coroutine scope, background work, or
 *                       mutable state of its own; safe to read concurrently across transports.
 * Standard 2 – Stage 5: Every collaborator is constructor-injected by [BridgeGraph] and verified
 *                       against both `LOCALHOST` and `RELAY` bindings (`BridgeGraphTransportsF1Test`).
 */
class TransportBinding(
    val kind: TransportKind,
    val bridge: BridgeService,
    val accessGate: SessionAccessGate,
    val policyEngine: PolicyEngine,
    val policyConfig: () -> PolicyConfig,
)
