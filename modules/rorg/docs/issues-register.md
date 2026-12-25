# RORG v1: issues / defect register

Deficiencies, ambiguities, severity, implications and resolution status for the RORG implementation plan. Record only; do not invent resolution or implementation results.

## How to use it

- IDs are `RIR-nnn`, in order, never reused.
- **Type:** `Defect`, `Deviation`, `Gap`, `Ambiguity` or `Risk`.
- **Status:** `Open`, `Accepted` (owner) or `Closed`.
- **Severity:** `High` (blocks security, architecture or correct implementation), `Medium`, `Low`.
- Close only when the closing condition is met; record date and pull request; keep the entry.

## Summary

| ID | Issue | Severity | Type | Status |
|---|---|---|---|---|
| RIR-001 | Document lacks explicit version code and revision-history section | Low | Gap | Open |
| RIR-002 | Numbered section headings use escaped dots (`1\.`) | Low | Ambiguity | Open |
| RIR-003 | Agent authentication mechanism for task grants left to Phase 1 contracts | Medium | Gap | Open |
| RIR-004 | Exact secure transfer protocol for PATs from Android to Cloudflare Worker unspecified | Medium | Gap | Open |
| RIR-005 | Class C agent definition and retrieval fallback matrix incomplete | Medium | Gap | Open |

## Entries

### RIR-001: Missing document version code

The change-control preamble requires a version code and revision date on correction, yet the plan contains no version field or history table.

**Implication:** Future authorised corrections cannot follow the stated versioning convention without first adding a baseline version.

**Closes when:** Owner accepts a baseline version (e.g. 1.0.0) via addendum or direct authorised insertion, or records that versioning begins on first correction.

**Notes:** Not a material technical or security defect; recorded externally per change-control rules. 2026-12-25 plan review.

### RIR-002: Escaped heading syntax

Several headings appear as `### 1\. Purpose`. This is valid escaped Markdown but can render inconsistently across renderers.

**Implication:** Minor readability / tooling friction; does not compromise interpretation of requirements.

**Closes when:** Owner accepts as intentional or authorises a pure-Markdown normalisation (outside direct-correction authority if treated as preference).

### RIR-003: Task-grant authentication to agents

Phase 1 tasks include “Define authentication between Gitana and RORG” and the decision table mentions “Protected delivery of task-scoped credentials”. The concrete mechanism (signed URL, short-lived bearer, mutual TLS, connector-mediated) is not fixed.

**Implication:** Implementers of Phases 6–8 cannot proceed without the Phase 1 contract decision.

**Closes when:** Phase 1 API / authorization model specifies the mechanism and acceptance tests exist.

### RIR-004: PAT transfer protocol

Phase 2 notes that Android Keystore does not secure transfer, and Phase 5 requires “secure credential transfer”. The concrete protocol (envelope encryption, one-time provisioning token, etc.) is left to Phase 1 / 5 design.

**Implication:** Security-critical path; absence of the protocol is intentional for Phase 1 but is an essential missing requirement until defined.

**Closes when:** Installation and Provisioning Contract v1 defines the transfer and storage model and tests exist.

### RIR-005: Class C agent fallback

Phase 8 acknowledges restricted agents and snapshot delivery, yet does not enumerate which agent classes are in scope for v1 or the exact fallback matrix when neither HTTPS nor snapshot is available.

**Implication:** Acceptance criteria for Phase 8 remain partially open until the matrix is written in the contracts.

**Closes when:** Phase 1 or Phase 8 deliverables include an explicit agent-class matrix and “no viable path” signalling.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established. Five issues recorded from plan review. No critical defects requiring direct plan correction identified. |
