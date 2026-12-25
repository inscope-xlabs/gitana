# RORG v1: decision register

Owner decisions required for the RORG implementation plan. A default is a proposal, not a decision. Only the owner's answer changes a status.

## How to decide

Write the option letter, the date and any conditions under an entry, or tell the implementing agent, who records your words. **A is always the proposed default.** Do not put secrets in this file.

**Status:** `Open`, `Decided`, `Superseded` (keep the entry and link its replacement).

## Summary

| ID | Question | Proposed default (A) | Blocks | Status |
|---|---|---|---|---|
| D-RORG-01 | Confirm Phase 1 contracts are binding before any implementation phase starts | Yes | — | Decided: A: Phase 1 accepted before Phases 2–9 |
| D-RORG-02 | Fine-grained PATs with read-only repository permissions as the only supported credential type for v1 | Yes | — | Decided: A: fine-grained PATs only |
| D-RORG-03 | Snapshot delivery required for Class C (restricted-network) agents in v1 | Yes | — | Decided: B: snapshot delivery deferred |
| D-RORG-04 | Multiple concurrent user-owned gateways supported with explicit per-task selection | Yes | — | Decided: A: multiple gateways, explicit selection |
| D-RORG-05 | Base features on the free tier | — | — | Decided |
| D-RORG-06 | Cloudflare credential storage and lifecycle in the RORG UI | — | — | Decided |
| D-RORG-07 | No agent identity on task grants | — | — | Decided |
| D-RORG-08 | Install each long-lived PAT separately after provisioning | — | — | Decided |
| D-RORG-09 | UI update and revoke for installed PATs | — | — | Decided |
| D-RORG-10 | PAT transfer gate fails closed | — | — | Decided |
| D-RORG-11 | Text is a capability class; loopback is a route | — | — | Decided |
| D-RORG-12 | May a Class B agent receive its link in ordinary chat? | Yes, narrowly | — | Decided: A: restricted link, 15 min maximum |

## Entries

### D-RORG-01: Phase 1 contracts binding

The plan states Phase 1 establishes the binding contracts for all subsequent work.

- **A.** No implementation of Phases 2–9 begins until the five Phase 1 deliverables are accepted.
- **B.** Parallel progress on Phase 2/3 is permitted against draft contracts, with a final contract freeze before Phase 5.

**Answer:** A. Owner: "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended."  
**Date:** 2026-12-25  
**Notes:** Raised during 2026-12-25 plan review. No material defect in the plan; decision recorded externally.

### D-RORG-02: Credential type

Plan baseline recommends fine-grained PATs, read-only permissions.

- **A.** Fine-grained PATs only; classic PATs rejected at validation.
- **B.** Both fine-grained and classic PATs accepted if scopes are verified read-only.

**Answer:** A. Owner: "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended."  
**Date:** 2026-12-25  
**Notes:** Raised during 2026-12-25 plan review. Option B depends on verifying read-only access, which is not currently possible by query (RIR-006). Classic PATs have no read-only scope for private repositories. D-RORG-10 applies to either option.

### D-RORG-03: Snapshot delivery for Class C agents

Phase 8 requires support for agents without direct network access. Class C means text only ([classes and routes](../../../docs/agent-classes-and-routes.md)). Free-tier limits also apply (D-RORG-05, RIR-008).

- **A.** Snapshot delivery is a v1 acceptance criterion for Class C agents.
- **B.** Snapshot delivery is deferred; Class C agents use alternative handoff only.

**Answer:** B (snapshot delivery deferred; Class C agents use alternative handoff only). Owner: "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended."  
**Date:** 2026-12-25  
**Notes:** Raised during 2026-12-25 plan review.

### D-RORG-04: Multiple gateways

Plan table lists “Multiple gateways | Explicit gateway selection for each task where necessary”.

- **A.** A user may register multiple gateways; tasks select one explicitly.
- **B.** One active gateway per user for v1; multi-gateway deferred.

**Answer:** A. Owner: "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended."  
**Date:** 2026-12-25  
**Notes:** Raised during 2026-12-25 plan review.

### D-RORG-05: Free tier

Base RORG features operate on the Cloudflare free tier. The user has the option to explicitly enable non-free components.

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** §2, Phases 3 and 8

### D-RORG-06: Cloudflare credentials

The RORG UI accepts and stores the user's Cloudflare credentials and provides lifecycle actions: update, replace, revoke, test and related.

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phases 2 and 4

### D-RORG-07: No agent identity

Task grants do not need an agent identity.

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phase 6: "Agent or execution identity" is removed from the grant bindings

### D-RORG-08: Post-provision PAT installation

Each long-lived PAT can be installed separately after provisioning, as an explicit "add credential to this gateway" step.

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phases 4 and 5

### D-RORG-09: Update and revoke

The UI provides update and revoke for installed PATs. The module does not become a general cloud dashboard.

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phases 4 and 5, §7

### D-RORG-10: Fail-closed transfer gate

A token is refused, before it leaves Gitana or is accepted by the gateway, unless it is shown to have only the permitted read access and to be scoped to the intended repository. An unclear result is a refusal. How this can be shown is open (RIR-006).

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phases 2 and 5

### D-RORG-11: Classes and routes

Text is a capability class (Class C). Loopback is a route. See [classes and routes](../../../docs/agent-classes-and-routes.md).

**Answer:** decided by the owner  
**Date:** 2026-12-25  
**Affects:** Phases 8 and 9

### D-RORG-12: Class B link delivery

A GET-only agent cannot send headers, and Phase 8 bars a bearer token from ordinary handoff text (RIR-007).

- **A.** Allow a short-lived, revocable, read-only link in the handoff, pinned to one commit and approved paths.
- **B.** Do not allow it; Class B has no direct RORG access.

**Answer:** A, with a maximum lifetime of 15 minutes and revocation when the task ends. Owner: "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended."  
**Date:** 2026-12-25  
**Notes:** Departs from the Phase 8 bar on bearer tokens in ordinary handoff text; see CR-RORG-002 and ADD-RORG-002. The 15-minute limit was the recommended condition, confirmed by the owner.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established. Four open decisions recorded from plan review. No decisions invented or approved. |
| 2026-12-25 | Recorded owner decisions D-RORG-05 to 11 and opened D-RORG-12. D-RORG-01 to 04 remain open. |
| 2026-12-25 | Owner decided D-RORG-01, 02, 03 (option B), 04 and 12. No formal decisions remain open. |
