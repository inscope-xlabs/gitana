# Closure of earlier Build Branch plans

Authority: [D-08](decision-register.md). **In force once the owner merges the change that adds this file.** From then,
the unified pilot is the only implementation pathway for Build Branch.

The open items are carried by [ADD-006 to ADD-012](addendum-register.md), which are `Proposed`. Approve or reject each
before merging. A rejected one means its item is not carried. While one is still `Proposed`, the rule it carries from a
closed plan is not dropped: in particular, do not delete a task branch before its outputs are archived and verified.

Closing a plan stops new work being taken from it. It does not delete the document, undo built code, or claim that
the plan's acceptance checks passed.

## 1. Disposition

Paths are under `docs/build-branch/`.

| Document | Kind | Disposition | What stays in force |
|---|---|---|---|
| `build-branch-minimum-end-to-end-poc-plan.md` | Plan | Closed | Nothing beyond the carried items below |
| `build-branch-poc-addendum-plan.md` | Plan | Closed | As reference: the BTC 1.1 and envelope rules that current code implements, until P2.7 (then read-only, ADD-005) |
| `build-branch-poc-v2-addendum-patch-delivery.md` | Plan | Closed | As reference: the patch input, admission and policy rules (§4 to §8, §10) |
| `poc-addendum-v3.txt` | Proposal | Closed | Only what v3.1 neither corrects nor extends, read with v3.1 (v3.1 header) |
| `poc-v3.1-remediation-addendum.md` | Plan and normative rules | Phased plan closed | All normative rules: branch model, gates, §18 decisions, retention (specification §2) |
| `README.md`, §4 and §7 | Stages and roadmap | Closed | The rest of the README as orientation; its references to POC or addendum scope now mean the pilot |
| `build-branch-system-architecture-functional-specification-v3.md` | Specification | **Kept** | All, as ranked in specification §2 |
| `build-branch-v3-specification-extension-git-patch-delivery.md` | Proposed specification extension | **Kept** | Still `Proposed`; see PIR-020 |
| `v3.1/` | Specification and schemas | **Kept** | All |

Not Build Branch plans, and unaffected: `docs/xgn/`, `docs/x31/`. The build records in `bbranch/docs/integration/`,
the runbook, the state transitions and the manual test record also stay as they are. All pilot and legacy registers
stay.

## 2. Where each open item went

Entries that name an ADD apply once that addendum is approved.

Found by reading the plans and, where noted, the source at `bfef18f`. Nothing was built or run.

| Open item | From | Now |
|---|---|---|
| Manual end-to-end run never recorded (empty test record) | POC plan §10, §11; addendum plan stage 5; patch plan §12 | ADD-008, AC-15, P7.3, PIR-016 |
| Dossier freeze, response issue and submission have no screen | v3.1 addendum phases 1 to 3 (code read) | ADD-007, UI-8, P5.2, PIR-015 |
| Duplicate any task from history (only drafts can be copied) | Addendum plan stages 2 and 5 (code read) | ADD-009, UI-9, P5.2, PIR-017 |
| Task history and retry as a new attempt | Addendum plan stage 5 | Already in the pilot: §10, §16, ATT-2 (P3.1, P5.1) |
| No branch deletion before a verified archive | POC plan; addendum plan §9 rule 9 | ADD-010, BR-5, P6.1, PIR-018 |
| Every v3 requirement implemented or deferred with a reason | README roadmap phase 7 | ADD-011, AC-16, P7.4, PIR-019 |
| Contract operations: documented conditions and failure modes | README roadmap phase 3 | ADD-011, P2.7, PIR-019 |
| Recovery, cancellation, expiry, execution state | README roadmap phase 4; addendum plan stage 5 | Already in the pilot: §7, §8 (Phases 3, 4; P6.4) |
| Manual handoff adapter and capability declaration | README roadmap phase 5 | Already in the pilot: §12 (P6.3) |
| Live broker enforcement (two unchecked v3.1 phase 2 items) | v3.1 addendum §14 | Not required (D-04 A); PIR-011 stays open |
| A contract that declares a checkable invariant cannot pass gate P5 | Code read | PIR-021 (no addendum; a limit of the current build) |
| Items no pilot phase will build | All plans | ADD-012, listed there |
| Token in memory only; credential brokerage | POC plan §14 | Token storage changed by D-03 B (P4.0); brokerage deferred (ADD-012) |
| Dedicated module; BTC profile | POC plan §14 | Settled: `:bbranch` (D-01), ADD-005 |
