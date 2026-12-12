# Build Branch unified pilot: addendum register

Corrections and changes to [specification v2](unified-build-branch-pilot-architecture-specification-v2.md). The
specification file is not edited in place while the pilot runs; approved addenda are read with it.

## How to use it

- IDs are `ADD-nnn`, never reused. Anyone may propose; only the owner approves.
- **Status:** `Proposed` (not in force), `Approved` (in force), `Rejected`, `Folded in` (merged into a new version).
- State the section affected, the exact replacement text, the reason and the evidence.

## Summary

| ID | Title | Affects | Status | Blocks |
|---|---|---|---|---|
| ADD-001 | There are three contract models | §4 B9, §6.3 | Proposed | P0.4, P2.1 |
| ADD-002 | The journal also records candidates | §4 B4, §14.1 | Proposed | P0.5, P2.6 |
| ADD-003 | Acceptance if only one profile ships | §17.2 AC-01 | Proposed (conditional on D-06 B) | — |

## Entries

### ADD-001: Three contract models

- **Reason:** specification §6.3 treats BTC 1.1 and 1.2 as `BuildTaskContract`. Version 1.2 is in fact a separate
  class, `bbranch/v31/contract/Btc12Contract`, holding a JSON document and its canonical bytes.
- **Replace** B9 with: "`TaskContract`, `BuildTaskContract` (BTC 1.1) and `Btc12Contract` (BTC 1.2) are separate
  models; `:bbranch` depends on no other Gitana module."
- **Add** to §6.3: "CON-1 and CON-2 apply to both BTC classes. Each keeps its own canonical byte form; both map to the
  one `TaskContract` subtype."
- **Decision:** · **Date:**

### ADD-002: Journal candidates

- **Reason:** B4 says the journal records only successes. `PatchApplicationService` also records a candidate commit
  before updating the ref.
- **Replace** B4 with: "The journal has no typed intent or outcome. Most entries mean success, but the patch path also
  records a candidate under the same `.done` name before the ref update."
- **Replace** the `operations/*.done` row of §14.1 with: "Classify by detail. A `COMMITTED:` entry, or a known success entry of the
  provisioner or committers, imports as `SUCCEEDED`; a `CANDIDATE:` or P1.2 intent entry imports as `OUTCOME_UNKNOWN`
  and is reconciled; an unrecognised entry is flagged. Nothing is assumed successful."
- **Decision:** · **Date:**

### ADD-003: AC-01 under a single profile

- **Reason:** AC-01 requires both profiles, while D-06 offers shipping one first.
- **If D-06 is B, replace** AC-01 with: "Several `single_branch` tasks are created and managed independently; existing
  dossier tasks are listed and readable."
- **Decision:** · **Date:**
