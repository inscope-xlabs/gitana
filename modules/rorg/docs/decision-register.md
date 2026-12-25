# RORG v1: decision register

Owner decisions required for the RORG implementation plan. A default is a proposal, not a decision. Only the owner's answer changes a status.

## How to decide

Write the option letter, the date and any conditions under an entry, or tell the implementing agent, who records your words. **A is always the proposed default.** Do not put secrets in this file.

**Status:** `Open`, `Decided`, `Superseded` (keep the entry and link its replacement).

## Summary

| ID | Question | Proposed default (A) | Blocks | Status |
|---|---|---|---|---|
| D-RORG-01 | Confirm Phase 1 contracts are binding before any implementation phase starts | Yes | Phase 2+ | Open |
| D-RORG-02 | Fine-grained PATs with read-only repository permissions as the only supported credential type for v1 | Yes | Phase 2, 5 | Open |
| D-RORG-03 | Snapshot delivery required for Class C (restricted-network) agents in v1 | Yes | Phase 8 | Open |
| D-RORG-04 | Multiple concurrent user-owned gateways supported with explicit per-task selection | Yes | Phase 6, 7 | Open |

## Entries

### D-RORG-01: Phase 1 contracts binding

The plan states Phase 1 establishes the binding contracts for all subsequent work.

- **A.** No implementation of Phases 2–9 begins until the five Phase 1 deliverables are accepted.
- **B.** Parallel progress on Phase 2/3 is permitted against draft contracts, with a final contract freeze before Phase 5.

**Answer:** (pending)  
**Date:** —  
**Notes:** Raised during 2026-12-25 plan review. No material defect in the plan; decision recorded externally.

### D-RORG-02: Credential type

Plan baseline recommends fine-grained PATs, read-only permissions.

- **A.** Fine-grained PATs only; classic PATs rejected at validation.
- **B.** Both fine-grained and classic PATs accepted if scopes are verified read-only.

**Answer:** (pending)  
**Date:** —  
**Notes:** Raised during 2026-12-25 plan review.

### D-RORG-03: Snapshot delivery for restricted agents

Phase 8 requires support for agents without direct network access.

- **A.** Snapshot delivery is a v1 acceptance criterion for Class C agents.
- **B.** Snapshot delivery is deferred; Class C agents use alternative handoff only.

**Answer:** (pending)  
**Date:** —  
**Notes:** Raised during 2026-12-25 plan review.

### D-RORG-04: Multiple gateways

Plan table lists “Multiple gateways | Explicit gateway selection for each task where necessary”.

- **A.** A user may register multiple gateways; tasks select one explicitly.
- **B.** One active gateway per user for v1; multi-gateway deferred.

**Answer:** (pending)  
**Date:** —  
**Notes:** Raised during 2026-12-25 plan review.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established. Four open decisions recorded from plan review. No decisions invented or approved. |
