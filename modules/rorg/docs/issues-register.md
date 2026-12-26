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
| RIR-001 | Document lacks explicit version code and revision-history section | Low | Gap | Accepted |
| RIR-002 | Numbered section headings use escaped dots (`1\.`) | Low | Ambiguity | Accepted |
| RIR-003 | Agent authentication mechanism for task grants left to Phase 1 contracts | Medium | Gap | Open |
| RIR-004 | Exact secure transfer protocol for PATs from Android to Cloudflare Worker unspecified | Medium | Gap | Open |
| RIR-005 | Class C agent definition and retrieval fallback matrix incomplete | Medium | Gap | Accepted |
| RIR-006 | Read-only PAT cannot be proven by a permission query | High | Gap | Open |
| RIR-007 | Class B agents cannot receive a grant as the plan stands | High | Gap | Accepted |
| RIR-008 | Repository snapshots may exceed free-tier limits | Medium | Risk | Open |
| RIR-009 | Gateway holds PATs before grants exist | High | Risk | Open |
| RIR-010 | Phase 7 needs retrieval methods defined in Phase 8 | Medium | Ambiguity | Accepted |
| RIR-011 | Minimum Cloudflare token and meaning of "revoke" undefined | Medium | Gap | Accepted |
| RIR-012 | Dependency map in §4 has lost its layout | Low | Defect | Closed |
| RIR-013 | Anonymous GitHub rate limit may block public-repository access | Medium | Risk | Open |

## Entries

### RIR-001: Missing document version code

The change-control preamble requires a version code and revision date on correction, yet the plan contains no version field or history table.

**Implication:** Future authorised corrections cannot follow the stated versioning convention without first adding a baseline version.

**Closes when:** Owner accepts a baseline version (e.g. 1.0.0) via addendum or direct authorised insertion, or records that versioning begins on first correction.

**Notes:** Not a material technical or security defect; recorded externally per change-control rules. 2026-12-25 plan review.

**Update 2026-12-25:** Accepted by the owner (option A): versioning starts at 1.0.0 on the first authorised correction.

### RIR-002: Escaped heading syntax

Several headings appear as `### 1\. Purpose`. This is valid escaped Markdown but can render inconsistently across renderers.

**Implication:** Minor readability / tooling friction; does not compromise interpretation of requirements.

**Closes when:** Owner accepts as intentional or authorises a pure-Markdown normalisation (outside direct-correction authority if treated as preference).

**Update 2026-12-25:** Accepted by the owner (option A): the escaped headings stay as they are.

### RIR-003: Task-grant authentication to agents

Phase 1 tasks include “Define authentication between Gitana and RORG” and the decision table mentions “Protected delivery of task-scoped credentials”. The concrete mechanism (signed URL, short-lived bearer, mutual TLS, connector-mediated) is not fixed.

**Implication:** Implementers of Phases 6–8 cannot proceed without the Phase 1 contract decision.

**Closes when:** Phase 1 API / authorization model specifies the mechanism and acceptance tests exist.

**Update 2026-12-25:** Mechanism specified in accepted Phase 1 contracts (`P1.2` §2, `P1.3` §5). Still `Open` until Phase 6–8 acceptance tests exist.

### RIR-004: PAT transfer protocol

Phase 2 notes that Android Keystore does not secure transfer, and Phase 5 requires “secure credential transfer”. The concrete protocol (envelope encryption, one-time provisioning token, etc.) is left to Phase 1 / 5 design.

**Implication:** Security-critical path; absence of the protocol is intentional for Phase 1 but is an essential missing requirement until defined.

**Closes when:** Installation and Provisioning Contract v1 defines the transfer and storage model and tests exist.

**Update 2026-12-25:** Transfer and envelope-storage model specified in accepted Phase 1 contract (`P1.4` §5, `P1.3` §3). Still `Open` until Phase 5 tests exist.

**Update 2026-12-25 (Phase 5):** Phase 5 client transfer protocol (`GatewayProvisioningClient`, `CredentialProvisioningService`, `GatewayAssociationCodec`) and gateway `PUT` `transferId` idempotency implemented with 17 new JVM tests (`:rorg:testDebugUnitTest` 80/80) and 13/13 `gateway.test.mjs` tests passing. Kept `Open` pending PR merge and owner review; live PAT transfer remains blocked fail-closed by `RIR-006`.

### RIR-005: Class C agent fallback

Phase 8 acknowledges restricted agents and snapshot delivery, yet does not enumerate which agent classes are in scope for v1 or the exact fallback matrix when neither HTTPS nor snapshot is available.

**Implication:** Acceptance criteria for Phase 8 remain partially open until the matrix is written in the contracts.

**Closes when:** Phase 1 or Phase 8 deliverables include an explicit agent-class matrix and “no viable path” signalling.

**Update 2026-12-25:** agent classes are now defined in [classes and routes](../../../docs/agent-classes-and-routes.md) (D-RORG-11). The Phase 8 matrix still has to be written into the contracts. RIR-003 is narrowed by D-RORG-07: no agent identity is needed.

**Update 2026-12-25:** D-RORG-03 (B) defers snapshot delivery; Class C uses alternative handoff. Still open: the Class C fallback matrix and "no viable path" signalling in the contracts.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Explicit agent-class/route fallback matrix and `ACCESS_UNSUPPORTED` (`NO_VIABLE_PATH`) signalling are now in accepted `P1.1` §7 & §7.1. Pull-request reference pending.

### RIR-006: Proving read-only access

GitHub offers no way to query a fine-grained PAT's permissions ([community discussion](https://github.com/orgs/community/discussions/156115)). A successful read does not show that writing is impossible.

**Proposed path (to test with real tokens):** refuse classic PATs; guide the user to create a one-repository token with Contents: read; probe write permissions of concern with deliberately invalid requests that cannot change anything, accepting only an explicit permission refusal. GitHub does not document whether permission is checked before validation. Probes cover only what is probed and may not reveal other repositories the token reaches. Alternative: GitHub App installation tokens, which state their permissions but change the PAT design.

**Closes when:** tests show read-only tokens pass and write-capable tokens fail, and the owner accepts the stated limits.

**Update 2026-12-25:** Owner chose direction A: fine-grained PATs, classic PATs refused, non-mutating write-permission probes, only an explicit permission refusal accepted. The owner reviews probe limits after real-token testing. Still open: those tests and the owner's acceptance of the limits.

**Update 2026-12-25 (draft review):** ADD-RORG-001 §4 also requires repository scope to be shown, which the drafted gate does not yet do. Real-token tests added in the credential model §4.3. The rule is unchanged and transfer stays blocked.

### RIR-007: Class B grant delivery

A GET-only agent cannot send headers, so the grant must be in the URL, and Phase 8 bars it from ordinary handoff text.

**Closes when:** D-RORG-12 is decided and reflected in the access contract.

**Update 2026-12-25:** D-RORG-12 decided (A, 15-minute maximum, revoked at task end; ADD-RORG-002). Still open: reflect it in the access contract.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Reflected in accepted `P1.2` §3.5 and `P1.3` §5.5 (15-min max TTL, revoked at task end, never in public README, redacted from logs). Implementation tests tracked in `P1.5` §6. Pull-request reference pending.

### RIR-008: Snapshots on the free tier

The free plan allows [10 ms CPU and 50 subrequests per request](https://developers.cloudflare.com/workers/platform/limits/). **Proposed path:** serve single files from a manifest, build snapshots on the phone, and make gateway-built snapshots a paid opt-in (D-RORG-05).

**Closes when:** a prototype shows the chosen method within free-tier limits.

**Update 2026-12-25:** D-RORG-03 (B) defers snapshot delivery. Still open: a prototype showing the retrieval method kept in v1 is within free-tier limits, or owner acceptance that this issue waits with snapshots.

### RIR-009: PATs before grants

PATs are provisioned in Phase 5; grants arrive in Phase 6. **Proposed path:** from Phase 3, refuse all private access without a valid grant.

**Closes when:** a test shows a provisioned gateway refuses ungranted private access.

### RIR-010: Phase order

**Proposed path:** settle the retrieval-method contract in Phase 1.

**Closes when:** the contract exists before Phase 7 handoffs are built.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Retrieval-method contract and fallback matrix accepted in `P1.1` §7 and `P1.2` §3.5 prior to Phase 7. Pull-request reference pending.

### RIR-011: Cloudflare credential

**Proposed path:** record minimum token permissions in Phase 1. "Revoke" deletes the stored copy and sends the user to Cloudflare to invalidate the token, unless a broader permission is approved.

**Closes when:** the Installation and Provisioning Contract defines both.

**Update 2026-12-25:** Owner chose direction A: "revoke" deletes Gitana's stored copy and directs the user to Cloudflare to invalidate the token. Still open: the Installation and Provisioning Contract must define this and the minimum permissions.

**Update 2026-12-25 (Phase 1 closeout):** `Accepted`. Both minimum Cloudflare token permissions and local-revoke semantics are defined in accepted `P1.4` §2. Implementation tests remain part of Phases 2 & 4. Pull-request reference pending.

### RIR-012: Dependency map layout

The §4 diagram reads as a flat list. A formatting correction is permitted by the plan's change control.

**Closes when:** the layout is restored with a version and date update.

**Update 2026-12-25:** Owner approved the layout correction (option A) in a dedicated pull request. Still open until that pull request is merged.

**Update 2026-12-25 (Phase 1 closeout):** Restored §4 diagram is present in `rorg-v1.md` v1.0.0; kept `Open` until PR merge reference is recorded.

**Closed 2026-12-25:** merged in [#158](https://github.com/inscope-xlabs/gitana/pull/158).

### RIR-013: Anonymous GitHub rate limit

The plan reads public repositories without authentication. GitHub limits unauthenticated REST requests to [60 per hour per IP address](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api). Workers send requests from shared addresses, so the allowance may be used up by other traffic.

**Implication:** public-repository reads may fail with rate-limit errors. Not yet measured.

**Proposed path:** measure from a deployed Worker. If it is a problem, allow an optional user-supplied read-only token for public repositories, which the plan permits for a supported operational reason.

**Closes when:** measurements exist and the public-repository handling is settled in the contracts.

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established. Five issues recorded from plan review. No critical defects requiring direct plan correction identified. |
| 2026-12-25 | Added RIR-006 to 012; updated RIR-003 and 005. |
| 2026-12-25 | Owner accepted RIR-001 and 002; chose directions for RIR-006, 011 and 012; updated RIR-005, 007 and 008. |
| 2026-12-25 | Added RIR-013; updated RIR-006 after review of the Phase 1 drafts. |
| 2026-12-25 | Phase 1 closeout: marked contract-only items RIR-005, RIR-007, RIR-010 and RIR-011 `Accepted` (PR refs pending). Updated RIR-003, RIR-004 and RIR-012. High-severity RIR-006 and RIR-009, plus RIR-003, RIR-004, RIR-008, RIR-012 and RIR-013, remain `Open`. |
| 2026-12-25 | Closed RIR-012 (#158 merged). |
| 2026-12-25 | Phase 5 note added to RIR-004 (Android client transfer, association codec, `PUT` `transferId` idempotency, and tests implemented). RIR-004, RIR-006, RIR-008, RIR-009, and RIR-013 remain `Open` pending PR merge, live testing, and owner review. |
