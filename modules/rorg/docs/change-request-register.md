# RORG v1: change request register

Proposed changes to approved scope, architecture or requirements of the RORG implementation plan. Do not invent approvals.

## How to use it

- IDs are `CR-RORG-nnn`, never reused.
- **Status:** `Proposed`, `Approved`, `Rejected`, `Withdrawn`.
- Only the owner may approve. Approved changes are reflected by an addendum or a new plan version; the authoritative plan is not silently rewritten.

## Summary

| ID | Title | Status | Affects |
|---|---|---|---|
| CR-RORG-001 | Owner changes to scope and requirements | Approved | §2, Phases 2 to 6, 8 |
| CR-RORG-002 | Class B link delivery and snapshot deferral | Approved | §5, Phases 1, 3, 8, 9 |
| CR-RORG-003 | Pre-authentication rate limit and revoked-credential `PUT` refusal | Proposed | API contract |
| CR-RORG-004 | Repository listing as the scope check in the PAT transfer gate | Approved | Credential model §4, API contract §7 |

## Entries

### CR-RORG-001: Owner changes to scope and requirements

Approved by the owner, 2026-12-25 (D-RORG-05 to 10). Reflected in [ADD-RORG-001](addendum-register.md). The plan file is unchanged.

### CR-RORG-002: Class B link delivery and snapshot deferral

Approved by the owner, 2026-12-25 (D-RORG-03 and 12): "Yes I accept the default; but defer the snapshots for now. I confirm the D-RORG-12 exception, do as recommended." Reflected in [ADD-RORG-002](addendum-register.md). The plan file is unchanged by this request.

### CR-RORG-003: Pre-authentication rate limit and revoked-credential `PUT` refusal

Proposed 2026-12-26. Commit `98f3940` added a per-IP limit of 20 requests per minute for unauthenticated admin requests, and made `PUT` on a revoked credential return `403`. Neither is in the accepted API contract. The code is on `main`; approval would add both to the contract.

### CR-RORG-004: Repository listing as the scope check in the PAT transfer gate

Adds a gate stage: `GET /user/repos` must show no private repository other than the target, and the target must be private.

Approved by the owner, 2026-12-29: "I accept that RORG checks a fine-grained token with the six write probes and a repository listing that must show only the target repository. These cannot prove that no other write permission exists, that no other repository is reachable, or that no extra read permission was granted. GitHub does not document that permission is always checked before validation."

## History

| Date | Change |
|---|---|
| 2026-12-25 | Register established empty. |
| 2026-12-25 | CR-RORG-001 recorded as approved. |
| 2026-12-25 | CR-RORG-002 recorded as approved. |
| 2026-12-26 | CR-RORG-003 recorded as proposed. |
| 2026-12-29 | CR-RORG-004 recorded as approved. |
