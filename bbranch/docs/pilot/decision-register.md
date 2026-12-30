# Build Branch unified pilot: decision register

Owner decisions. A default is a proposal, not a decision. Only the owner's answer changes a status.

## How to decide

Write the option letter, the date and any conditions under an entry, or tell the implementing agent, who records your
words. **A is always the proposed default.** Do not put secrets in this file.

**Status:** `Open`, `Decided`, `Superseded` (keep the entry and link its replacement).

## Summary

| ID | Question | Proposed default (A) | Blocks | Status |
|---|---|---|---|---|
| D-01 | Where does Build Branch code live? | Keep `:bbranch` and `bridge/` | Phase 0 | Decided |
| D-02 | How do BTC and `TaskContract` become one? | `TaskContract` subtype, BTC bytes preserved | P0.4, P2.1 | Decided |
| D-03 | Persist the GitHub token? | No | P4.2 | Decided |
| D-04 | Is live broker enforcement required for the pilot? | No | P6.3 | Decided |
| D-05 | Approve Room in `:bbranch` and WorkManager? | Yes to both | P2.2, P4.4 | Decided |
| D-06 | Are both delivery profiles in the pilot? | Yes | P0.2 | Decided |
| D-07 | Retention for `single_branch` tasks? | Until the operator deletes | P6.5 | Decided |
| D-08 | What happens to the earlier Build Branch plans? | Close them; keep specifications and registers | — | Decided |
| D-09 | Pull workflow merge forward ahead of full P3/P5? | Parts of P3.3, P5.1, P5.2 and P5.3 pulled forward | Stage 1–5 (PIR-003) | Decided |
| D-10 | Add task package import and export outside the pilot phases? | Task package import and export added outside the pilot phases (`bbranch-task-package` v1) | Stage 6.1–6.3 | Decided |
| D-11 | How is Phase 2 closed? | Closed on the answered questionnaire; PIR-022 accepted as a loss, PIR-023 and PIR-024 fixed (#138) | Phase 3 | Decided |
| D-12 | How does Phase 3 land? | Integration branch `phase-3`; transition boundary writes the ledger entry in the same Room transaction, with redaction; P3.3 lists what D-09 delivered | P3.1 to P3.5 | Decided |
| D-13 | What closes Phase 4 and opens Phase 5? | All defaults in `phase-4-5-decisions.md` | Phase 4, Phase 5 | Decided 2026-12-30 |

## Entries

### D-01: Code location

Specification v1 required code under `app/src` and `bridge` under `app/`. The repository has `:bbranch` and `bridge/`
at the root.

- **A.** Keep the current layout.
- **B.** Restructure first, as a separately approved change. Cost: a large move with no functional gain, before any
  pilot work.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:**  

### D-02: One contract

- **A.** `TaskContract` subtype `gitana.build`; BTC canonical JSON stays the hashed form.
- **B.** BTC stays a serialisation profile with a two-way adapter to `TaskContract`.

See ADD-005: there are two BTC classes to map, not one.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:** Owner refined 2026-12-13 (ADD-005): subtype `typeId = gitana.buildbranch`; preferred codec BTC v1.3; single implementation class. D-02 A still holds (one subtype; frozen bytes of every version kept verbatim).  

### D-03: GitHub token

- **A.** Memory only. Recovery of authenticated work waits for the operator to enter the token again.
- **B.** Keystore-backed storage, allowing background reconciliation. Needs its own security review.

**Answer:** B  
**Date:** 2026-12-12  
**Notes:** Create an addendum requiring a sub-phase to satisfy this decision. See ADD-004.

### D-04: Push broker

- **A.** Not required. Gitana does the writing (W1); direct agent pushes are labelled unbrokered (W3).
- **B.** Deploy the broker and add its live adversarial tests to the acceptance gate.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:**  

### D-05: Dependencies

- **A.** Room (with compiler and test artifacts, via KSP) in `:bbranch`, and WorkManager for local work only.
- **B.** Room only; local work runs on app start.

WorkManager is not in the version catalogue today, so A adds a new dependency.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:**  

### D-06: Delivery profiles

- **A.** Both `single_branch` and `dossier`.
- **B.** `single_branch` first; dossier tasks visible read-only. If chosen, see ADD-003.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:**  

### D-07: Retention for `single_branch`

- **A.** Keep until the operator deletes.
- **B.** Apply the V31-OI-13 periods.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:**  

### D-08: Closure of earlier plans

- **A.** Close the earlier plans, keep the specifications and registers, and carry open gaps into pilot addenda.
- **B.** Leave the earlier plans open beside the pilot.

**Answer:** A  
**Date:** 2026-12-12  
**Notes:** Owner: "Yes. I need official closure on existing build branch plans - but keep the specs and registers;
migrate existing gaps to v2 pilot addendums so as to realise a single implementation pathway for Build Branch."
Takes effect when the owner merges the change that records it. It authorises no work package and does not by itself
change the status of specification v2. Disposition: [plan-closure.md](plan-closure.md).

### D-09: Workflow merge pulled forward

- **A.** Pull forward parts of **P3.3**, **P5.1**, **P5.2** and **P5.3** under the [pre-phase workflow merge plan](pre-phase-workflow-merge-plan.md) so the wizard ends at provisioning, post-provision actions run on a dedicated task screen, and progress persists in Room across restarts (`PIR-003`).
- **B.** Wait for full `P0.2`, `P3.1`, and `P4` before persisting guided-setup progress or uniting the screens.

**Answer:** A  
**Date:** 2026-12-16  
**Notes:** Owner decision dated 2026-12-16 ([pre-phase-workflow-merge-plan.md](pre-phase-workflow-merge-plan.md)): parts of P3.3, P5.1, P5.2 and P5.3 are pulled forward; full transition rules (`P3.1`), recovery/reconciliation (`P4`), and `v3.1` remain out of scope until later phases.

### D-10: Task package import and export

- **A.** Add task package import and export (`bbranch-task-package` v1) outside the pilot phases under [task-package-plan.md](task-package-plan.md), keeping contract format, delivery checks, `PathPolicy`, and `v3.1` unchanged, and limiting import to local setup drafts.
- **B.** Defer task package import and export until after all pilot phases complete.

**Answer:** A  
**Date:** 2026-12-17  
**Notes:** Task package import and export added outside the pilot phases per [task-package-plan.md](task-package-plan.md).

### D-11: Phase 2 closeout

Answered by the owner in [phase-2-closeout-decisions.md](phase-2-closeout-decisions.md), dated 2026-12-20.

- **Answer:** Q1 to Q3 A, Q4 B, Q5 to Q15 A, Q16 NO, Q17 A. P3.1 to P3.5 each YES.
- **Q4 B:** PIR-022 (files collected before P2.3 cannot be opened) is accepted as a loss. It is not fixed. Build Branch has not been operated end to end on a device, so the owner accepted that no old-layout files need rescuing.
- **Q1, Q2 A:** PIR-023 and PIR-024 fixed before closing P2.6 (#138, merged; Build Debug APK green on `e269360`).
- **Q3 A:** PIR-025 closed on CI evidence: #117, #119, and `Build Debug APK #209` on `0fcc6a2`. The merge commit `6023f28` has no check runs of its own.
- **Q5 A:** `BuildTaskContract` and `Btc12Contract` stay live until P6.6, then legacy readers only (ADD-005 amended).
- **Q7 A, Q8 A:** PLN-4 sections written (#139) and `AgentPromptBuilder` checked; it serves the proof-of-concept flow and is unchanged. Moving that flow to 1.3 is P6.3.
- **Q10 A:** P0.2 is written in `design/transition-tables.md` (#140). The owner's merge is the approval, and P3.1 code does not start before it.
- **Q16:** NO change to AUTH-4, AUTH-5 or AUTH-6. The owner merges every pull request.
- **Q17 A:** ADD-013 stays Proposed.
- **Takes effect** when the owner merges the change that records it. It marks nothing Done by itself.

### D-12: How Phase 3 lands

- **Q12 A:** work lands on an integration branch `phase-3`, reviewed per package, and merges to `main` when P3.5's gates are met.
- **Q13 A:** each package is a separate pull request, in order P3.1, then P3.2 to P3.4, then P3.5.
- **Q14 A:** the transition boundary writes the ledger entry in the same Room transaction as the state change (LIF-6). Text entering the ledger is redacted first, and the GitHub token is never recorded.
- **Q15 A:** the first pull request of P3.3 lists what D-09 already delivered and what remains.

### D-13: Phase 4 and Phase 5 decisions
**Answer (owner, 2026-12-30):** every default in `phase-4-5-decisions.md`.
- P4.0 to P4.4 authorised (P4.0 to P4.3 retrospectively); P5.1 to P5.3 authorised, in order.
- Merging the close-out pull request (#173) stands in for one pull request per Phase 4 package.
- Delivery: #173, then separate pull requests for P4.4, P5.1, P5.2 and P5.3. The owner merges each.
- The Phase 5 phone check is required before Phase 5 is `Done`.
- ADD-013, ADD-014 and ADD-015 stay `Proposed`.

## Related authorisations

Separate from the decisions above. Blank means **not authorised**.

| ID | Authorisation | Answer | Date |
|---|---|---|---|
| AUTH-1 | Implement Phase 0 documents | YES | 2026-12-12 |
| AUTH-2 | Implement Phase 1 | P1.1, P1.2, P1.3: YES | 2026-12-12 |
| AUTH-3 | Implement later phases (name them) | P2.1, P2.2, P2.3, P2.4: YES (2026-12-13); P2.5, P2.6: YES (2026-12-14); P2.7: YES (2026-12-15); Pre-phase workflow merge Stage 1 (parts of P3.3, P5.1, P5.2, P5.3): YES; **P3.1 to P3.5: YES (2026-12-20), each with its gate:** P3.1 after P0.2 and this closeout are merged; P3.2, P3.3 and P3.4 after P3.1 is merged; P3.5 after P3.2 to P3.4 are done, an automated upgrade test from a populated old install passes, and the owner has checked a device; **P4.0 to P4.4 and P5.1 to P5.3: YES (2026-12-30, D-13)** | 2026-12-30 |
| AUTH-4 | Add approved dependencies | YES | 2026-12-12 |
| AUTH-5 | Merge without separate approval | NO | 2026-12-12 |
| AUTH-6 | Live GitHub or device operations by an agent | YES | 2026-12-12 |

These apply to this pilot only. Authorisations recorded in `docs/x31/` do not carry over.
