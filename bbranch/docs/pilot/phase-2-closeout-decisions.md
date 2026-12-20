# Build Branch pilot: Phase 2 closeout and Phase 3 clearance

**For:** the owner. **Prepared:** 2026-12-19 by the implementing agent. **Status:** `Answered 2026-12-20` (recorded as D-11 and D-12). Nothing here is
decided, authorised or recorded until you answer. Merging the change that records your answers is what makes them
binding (the pattern of D-08).

Baseline: `main` at `375d301`. Facts below come from the registers and from reading the source. **Nothing was built or
run to prepare this document.** Findings PIR-023 to PIR-025 were found by code reading and were never reproduced.

## How to answer

Write a letter and the date under each **Answer**, or send one line such as `Q1 A, Q2 A, Q3 A, Q4 B, ... Q12 A`.
**A is my recommended default, not a decision.** Add conditions in Notes. Leave a question blank to leave it open.
No secrets in this file.

## 1. Where Phase 2 stands

| Package | Status | Evidence | Open |
|---|---|---|---|
| P2.1 contract mapping | Done | #107, #108; CI #176 | — |
| P2.2 Room database | Done | #110; CI #184 | — |
| P2.3 artifact store | Done | #111; CI #186 | PIR-022 (old-layout files) |
| P2.4 durable journal | Done | #112, #113; CI #188, #189 | — |
| P2.5 record projection | Done | CI green, owner confirmed 2026-12-14 | — |
| P2.6 migration | **In review** | `c32b440`, `cd7f322`; CI green | PIR-023, PIR-024 |
| P2.7 BTC 1.3 cut-over | **In review** | #116 to #119; CI green | PIR-025 (merged, see Q3); four gaps (Q5 to Q8) |

**Phase 2 exit (spec §18):** AC-02, AC-10, AC-11, all `Not demonstrated`. See Q9.

## 2. Phase 2 closeout decisions

### Q1: PIR-023, migration claims more than the evidence proves

The importer sets an attempt to `ISSUED` with no handoff record, to `SIGNED_OFF` with no sign-off record, and gives
every published guided contract a branch row `OWNED` with no journal entry that created it. Records are not marked
unverified (MIG-2). Spec §14.2: an imported task must not be more advanced than its evidence.

- **A. Fix before closing P2.6.** Derive each state only from evidence, or record it as unknown with an attention
  condition, mark imported records unverified, and add a test for each. One small PR.
- **B. Close P2.6 and carry PIR-023 to P4.1** (reconciliation), as a known limitation.

**Recommendation: A.** P3.5 runs the final migration and then stops writing the legacy stores. Whatever the importer
claims then becomes the authoritative record, and P4.1 would be repairing it after the fact.

**Answer:** A **Date:** 20 Dec, 2026 **Notes:**

### Q2: PIR-024, the completion marker hides repairable failures

`migrate` writes its completion marker even when a source was corrupt or a chain was broken, and later runs return
early, so a repaired source is never imported. Issues from non-task sources are returned but not stored (MIG-3, MIG-4).

- **A. Fix before closing P2.6.** Write the marker only when nothing is unresolved (or per source), and persist the issues.
- **B. Close P2.6 and carry it to P3.5**, which re-runs the migration anyway.

**Recommendation: A**, in the same PR as Q1. B is workable only if P3.5 is not allowed to start until it is fixed,
which is A with a delay.

**Answer:** A  **Date:** 20 Dec, 2026 **Notes:**

### Q3: PIR-025, source of `created_by`

Guided setup was done in #117. The dossier flow was done in #119, which is merged: `V31Workflow.freeze` verifies the
operator and refuses unless `contract.created_by` matches. The register still says "closes when #119 is merged".
I did not re-check CI on that merge.

- **A. Record PIR-025 as closed**, evidence #117, #119 and their tests (`OPERATOR_NOT_VERIFIED`, creator mismatch).
- **B. Keep open** until I confirm CI on #119's merge commit.

**Recommendation: A**, conditional on me confirming that CI result in the closeout PR.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q4: PIR-022, files collected before P2.3

P2.3 reads only `<taskId>/<attemptId>/`. Files collected or archived by an earlier build are on the device but cannot
be opened or verified. Not reproduced on a device. You stated on 2026-12-13 that Build Branch has not been operated end
to end on a device, so these may be test data only.

- **A. Build a read fallback for the old layout** with an upgrade test.
- **B. Accept the loss** and record it. Old files stay on disk untouched; they are simply not shown.

**Recommendation: B**, if you confirm no real task output sits in the old layout. If any does, choose A.

**Answer:** B  **Date:** 20 Dec, 2026  **Notes:**

### Q5: Design §7 step 4, the legacy contract classes stay live

`BuildTaskContract` (carries the frozen 1.3 bytes) and `Btc12Contract` (the dossier reader, now reading 1.3) have not
become legacy-only readers. Moving about 57 call sites to `BuildBranchContract` is not done.

- **A. Defer to P6.6 (legacy removal).** Amend ADD-005 so they "remain live until P6.6, then legacy readers only".
- **B. Do it now** as an extra P2.7 slice, before Phase 3.

**Recommendation: A.** The change is large and mechanical, adds no behaviour, and Phase 3 does not need it. B delays
Phase 3 and touches the files P3.2 to P3.4 are about to change.

**Consequence for AC-10** ("one contract model"): under A it is only partly true until P6.6. See Q9.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q6: Continuing a legacy (1.1 or 1.2) task through a new 1.3 revision (CON-5)

Not built. Legacy tasks open read-only; the way forward today is a new task.

- **A. Defer to P5.2** (task workspace; it already carries "duplicate a task", ADD-009). Legacy tasks stay read-only meanwhile.
- **B. Build it in Phase 2.**
- **C. Drop it.** New task only, recorded as a deliberate limit.

**Recommendation: A.** The two known 1.1 contracts may be test runs (design §6), so urgency is low.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q7: PLN-4, contract operations still undocumented

`design/contract-operations.md` covers freeze (both profiles) and reading old tasks. Still missing (its §4):
provisioning the contract onto the branch, collecting and checking a delivery against the digest, the dossier response
and transfer gates, and legacy migration. PLN-4 says "by the end of the BTC 1.3 cut-over".

- **A. Write the missing sections** in the closeout PR, each statement checked against the code and a named test.
- **B. Defer to P7.4**, the acceptance record.

**Recommendation: A.** It is documentation only, and P3.1's transition tables will need those pre- and post-conditions.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q8: `AgentPromptBuilder` is unchanged

It builds the original flow's handoff text and was not touched by P2.7. Whether its text still matches BTC 1.3 is not
recorded.

- **A. Check it in the closeout PR and fix any mismatch.**
- **B. Defer to P6.3** (handoff port).

**Recommendation: A** for the check; a fix that is more than a wording change moves to P6.3.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q9: Phase 2 acceptance (AC-02, AC-10, AC-11)

- **AC-02** stable `taskId` through lifecycle and migration. **AC-11** migration verified and non-destructive.
- **AC-10** one contract model, published digests unchanged.

- **A.** Accept AC-02 and AC-11 once Q1 and Q2 are fixed. Accept AC-10 **in part**: digests unchanged is shown, "one
  model" is deferred to P6.6 under Q5 A, and the record says so.
- **B.** Accept none until Q5 is done (that is Q5 B).
- **C.** Accept all three now on the existing tests.

**Recommendation: A.** C would record AC-10 as met when the code still has three contract models. Acceptance is yours
alone; I will record exactly what you choose.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### What the closeout PR contains if you answer as recommended

A `Phase 2 closeout` PR (or two): the importer fixes for Q1 and Q2 with tests, the PLN-4 sections (Q7), the prompt
check (Q8), PIR-025 closed (Q3), PIR-022 accepted (Q4), ADD amendment for Q5, registers updated, P2.6 and P2.7 moved to
`Done` and AC rows recorded as you chose. You merge it; I do not.

## 3. Phase 3 clearance

Phase 3 is five packages, **P3.1 to P3.5**, none authorised today. P3.1 depends on **P0.2** (transition tables), which
is authorised (AUTH-1) but **not written**. Spec STA-5: the tables MUST be approved before Phase 3. So clearing Phase 3
cannot mean starting code on the same day; it can mean everything is authorised and gated in order.

```text
P0.2 tables approved ──► P3.1 ──► P3.2 ┐
Phase 2 closed ────────┘        P3.3 ├──► P3.5 cut-over
                                 P3.4 ┘
```

### Q10: P0.2, transition tables

- **A. Write `design/transition-tables.md` now** (phase, attempt, delivery, repository and operation tables with actor
  and preconditions; mapping from `BuildBranchLifecycle`, `TaskStates` and v3.1 states), as its own PR. **Your merge is
  the approval**, as with P0.4. P3.1 code may not start before it.
- **B.** Wait until Phase 2 is closed before writing it.

**Recommendation: A.** It is documents only and can run in parallel with the Phase 2 closeout.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q11: Authorise the Phase 3 packages

Each is authorised under AUTH-3 with the **gates** shown. A gate not met means the agent stops and says why.

| ID | Work | Default | Gates |
|---|---|---|---|
| P3.1 | Transition boundary and application use cases | YES | P0.2 merged; Phase 2 closeout merged |
| P3.2 | Original flow routed through it | YES | P3.1 merged |
| P3.3 | Guided setup routed through it; persist provisioned task (PIR-003). Only the part **not** already pulled forward by D-09 | YES | P3.1 merged |
| P3.4 | v3.1 (dossier) flow routed through it; profile gates | YES | P3.1 merged |
| P3.5 | **Cut-over:** run the final migration, stop writing the legacy stores, release note | YES, to build; see Q12 for when it is switched on | P3.2 to P3.4 done; automated upgrade test from a populated old install; **your device check** |

- **A.** All five as above (**recommended**).
- **B.** P3.1 to P3.4 only. P3.5 is authorised later, separately.
- **C.** Other (name them).

Why P3.5 has a harder gate: it is the one step that cannot be undone by reverting code. Once the legacy stores stop
being written, a downgrade loses what was written after.

Per package, write YES or NO: P3.1 YES  P3.2 YES  P3.3 YES  P3.4 YES  P3.5 YES

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q12: How Phase 3 lands (no dual writing, PLN-2)

PLN-2 forbids dual writing: readers and writers switch together in one release. One package per pull request still
applies.

- **A. Integration branch `phase-3`.** P3.1 merges to `main` (additive, switched off). P3.2 to P3.4 are separate PRs
  into `phase-3`. After the device check, `phase-3` merges to `main` as the cut-over (P3.5). Only you merge.
- **B. Everything to `main`, behind an off-by-default switch** that selects the new authority at runtime. Simpler to
  review per PR, but both code paths exist on `main` until the switch is flipped.
- **C. One large PR** for P3.2 to P3.5. Not recommended: hard to review.

**Recommendation: A.** B keeps two writers of lifecycle state on `main`, which is what Phase 3's exit forbids.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q13: Coding Standards target

Spec PLN-3: transition, persistence, journal and recovery code reaches Standard 2 (stages 4 and 5) before Phase 7.

- **A.** P3.1 and the persistence parts of P3.3 reach **S2 before they are marked Done**; P3.2, P3.4, P3.5 are S1.
- **B.** All S1 now, S2 for everything in Phase 7.

**Recommendation: A.** The transition boundary is the code everything else trusts.

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q14: The audit ledger and transitions

The audit ledger (schema v3) is written today by ViewModels, after the fact, and best-effort. P3.1 requires "one
transaction for state and event".

- **A. The transition boundary writes the ledger entry in the same Room transaction** as the state change and the
  event. The ViewModel-level `auditStep` calls for those transitions are then removed so nothing is recorded twice.
  Text entering the ledger is redacted first (the 300-character GitHub error text is unredacted today).
- **B. Leave the ledger as it is**, written separately.

**Recommendation: A.** Same database, so it costs nothing extra, and it makes the ledger complete for transitions.
It also removes the gap behind ADD-013 (#134, Proposed).

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q15: Work already pulled forward by D-09

Parts of P3.3, P5.1, P5.2 and P5.3 were delivered in the workflow-merge stages 1 to 5. Which parts of P3.3 remain is
not written down in one place.

- **A.** P3.3's first PR starts with a short list of "delivered by D-09 / remaining", checked against the code, and
  does only the remainder.
- **B.** Redo P3.3 in full for clarity.

**Recommendation: A.**

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

### Q16: Standing authorisations during Phase 3

| ID | Authorisation | Current | Default for Phase 3 |
|---|---|---|---|
| AUTH-4 | Add approved dependencies | YES | unchanged |
| AUTH-5 | Merge without separate approval | NO | **unchanged: you merge every PR** |
| AUTH-6 | Live GitHub or device operations by an agent | YES | unchanged |

**Answer (change any?):** NO  **Date:** 20 Dec, 2026

### Q17: ADD-013 (ledger as a resume brief, proposed in #134)

- **A. Leave `Proposed`.** Revisit after P3.1 (Q14) and with P6.3 (handoff).
- **B. Approve now.** Approval still authorises no work package.
- **C. Reject.**

**Recommendation: A.**

**Answer:** A  **Date:** 20 Dec, 2026  **Notes:**

## 4. What I will record when you answer

In the same PR, from your answers: the register rows and history lines; AUTH-3 amended to name the packages you said
YES to, with their gates; D-11 (Phase 2 closeout) and D-12 (how Phase 3 lands, Q12 to Q14) in the decision register;
the ADD amendment if Q5 is A; PIR-022 to PIR-025 dispositions. I will not mark a package `Done` without its evidence,
and I will not merge anything.

## 5. Risks to know before you answer

- **Nothing in Phase 2 or 3 has run on a device.** PIR-016 notes the device run is last (P7.3). A first device run
  before the P3.5 cut-over would find faults sooner; Q11's P3.5 gate already asks for one check there.
- **Phase 3 touches all three flows at once.** It is the largest change in the plan. Q12 A limits the risk to
  one release you control.
- **`main` has changed under the plan.** The audit ledger, boot guard, diagnostics and task package import were added
  outside the pilot phases. P3.1 must account for the ledger (Q14); the plan does not mention it.
