# Build Branch pilot: Phase 4 and Phase 5 decisions

> **Record.** Completed by the owner and uploaded on 2026-12-30. Every answer was left blank with "Accept all defaults" set to YES, so every answer is **A**. The signer's name is left out of this copy.
>
> **Note on C7.** C7 is marked Pass, but no build then contained the start-up recovery it tests (it arrives with #173). It is recorded as reported and must be run again on a build that includes #173.

Prepared 2026-12-29 against `main` at `cb2a37a`.
Sources in `bbranch/docs/pilot/`: implementation plan §7 and §8, plan completion register, decision, issues and addendum registers, specification v2.

## How to answer

1. Write a letter after each **Answer:**. **A is always the recommended default.**
2. To take every default, set the line below to `YES` and fill in only the answers you want to change.
3. Device results in Part 5 have no default. They record what you actually saw.
4. Do not put tokens or other secrets in this file.

**Accept all defaults (A) for every blank answer:** YES (YES / NO)

Nothing is authorised until you fill in the line above or the individual answer, and sign at the end.

---

## Part 1: Phase 4 authorisation and completion

### Q1. Authorise P4.0 to P4.3?

Their code is on `main` and their rows say `In review`, but `Authorised` is still `No`. Each was run on your instruction.

- **A.** Authorise all four, noted as retrospective, under AUTH-3.
- **B.** Authorise only those named here: ______
- **C.** Do not authorise. They stay `In review`.

**Answer:**

### Q2. What counts as the merged pull request for Done?

These packages have no pull request of their own. The Build Debug APK run on pull request #172 passed on a commit (`634438e`) that contains all of the Phase 4 code.

- **A.** Merging the close-out pull request records your acceptance of the existing commits and a green CI run on that pull request, in place of one pull request per package. This was done for P1.1 to P1.3.
- **B.** Require a separate pull request per package.

**Answer:**

### Q3. Recovery does not run when the app starts

Requirement `RCV-3` says recovery runs on app start for all unfinished tasks. In the code, it is triggered only when you save a token. With a token already stored, restarting the app recovers nothing. This finding is from reading the code and has not been reproduced on a device.

- **A.** Fix it now: after the stored token loads, run recovery at app start, with tests. P4.1 and P4.2 become `Done` only after this. Record it as a new issue.
- **B.** Mark P4.1 and P4.2 `Done` now and fix it in Phase 5.
- **C.** Change `RCV-3` so recovery runs only when a token is saved.

**Answer:**

### Q4. P4.4: background work

`D-05` already approved WorkManager, and AUTH-4 approves adding it. The specification uses it only for work that needs no token: artifact verification, temporary-file cleanup and retention.

- **A.** Authorise P4.4 with WorkManager.
- **B.** Authorise P4.4 as an app-start equivalent, with no new dependency.
- **C.** Defer P4.4. Phase 4 stays open.

**Answer:**

### Q5. Threat model (P0.3)

`P4.0` depends on it. The draft in `design/threat-model.md` covers only token storage and repository history. P0.3 also asks for shared input, patch admission, grants and cleanup.

- **A.** Accept the token-storage part now so P4.0 can proceed. Extend the draft to the other topics, for your approval before Phase 4 closes.
- **B.** Approve the draft as it is and mark P0.3 `Done`.
- **C.** Require the full document before P4.0 can be `Done`.

**Answer:**

---

## Part 2: Phase 4 issues

### Q6. `PIR-007`: one lock for every task (High)

Fixed by P4.3, with `V31ConcurrencyAndDurableLockTest`.

- **A.** Close when P4.3 is marked `Done`.
- **B.** Keep open until a two-task check on a phone.

**Answer:**

### Q7. `PIR-010`: recovery after the token is gone (Medium)

- **A.** Close after the Q3 fix and the Part 5 token checks pass.
- **B.** Close now on the unit tests.

**Answer:**

### Q8. `PIR-014`: a write made but not yet recorded blocks resume (Medium)

The issue closes when a test interrupts between the write and the record, and recovery resumes the task. The register records no such test.

- **A.** Add the test, fix what it shows, then close.
- **B.** Accept the issue for the pilot. It fails safely.

**Answer:**

### Q9. `PIR-032`: the operation journal is still a file, not in the database (Medium)

- **A.** Accept for the pilot and revisit in P6.6, when the old stores are removed.
- **B.** Move the journal into the database before Phase 4 closes.

**Answer:**

### Q10. Tests that failed once and passed on rerun: `PIR-031`, `PIR-036` (Low)

- **A.** Fix both in the close-out. Close each after three green CI runs in a row.
- **B.** Accept both and leave them.

**Answer:**

### Q11. `PIR-001` (one task only) and `PIR-003` (setup progress lost on restart), both High

Both were addressed in Phase 3, which is `Done`.

- **A.** Close `PIR-001` on its ten-task restart test. Close `PIR-003` after the restart check in Part 5.
- **B.** Close both now.
- **C.** Keep both open until Phase 7.

**Answer:**

### Q12. Acceptance criteria `AC-05`, `AC-06`, `AC-07`, `AC-12`

These are the Phase 4 exit: recovery without duplicates, mismatches not adopted, no cross-repository redirection, no reliance on in-memory state.

- **A.** Accept each once its tests pass in CI after the Q3 and Q8 work. The close-out names the test for each.
- **B.** Accept only after the Phase 7 device run.

**Answer:**

---

## Part 3: Phase 5 authorisation and scope

### Q13. Authorise P5.1 to P5.3?

P5.1 depends only on Phase 3, which is `Done`. P5.2 follows P5.1, and P5.3 follows P5.2.

- **A.** Authorise all three, in order. P5.1 starts after the Q3 fix, without waiting for the rest of Phase 4.
- **B.** Authorise all three, to start only when Phase 4 is `Done`.
- **C.** Authorise P5.1 only.

**Answer:**

### Q14. Work already delivered early

The workflow merge (`D-09`) built parts of P5.1 to P5.3, such as the home list, task screen and shared-text routing.

- **A.** List what exists first, then build only the remainder. Keep the existing screens.
- **B.** Rebuild the dashboard and workspace as new screens.

**Answer:**

### Q15. Dashboard search and sort

The specification requires both and does not define them. Its filters are already defined in §10.2.

- **A.** Search title, repository and task ID. Sort by last activity (newest first, the default), title or repository.
- **B.** Other: ______

**Answer:**

### Q16. Archive action

The filters include `Archived`, and the database has an archive flag. No package says how a task is archived.

- **A.** Add archive and unarchive in P5.1. It hides the task and deletes nothing.
- **B.** Leave archiving to P6.5 and hide the filter until then.

**Answer:**

### Q17. Dossier tasks from the app (`PIR-015`, `ADD-007` approved)

The app has an operator screen, but no screen calls freeze, issue or submit.

- **A.** Build all of them in P5.2.
- **B.** Build create and freeze in P5.2; move issue and submit to P6.3.

**Answer:**

### Q18. Duplicate a task (`PIR-017`, `ADD-009` approved)

- **A.** Duplicate any task into a new draft, copying the contract fields, limits, delivery mode and path rules. No attempts, branches or history are copied.
- **B.** Duplicate guided-setup tasks only.

**Answer:**

### Q19. Shared or pasted input (`UI-6`)

- **A.** Always ask which task and attempt, even when only one can receive it.
- **B.** Preselect when only one can receive it, and ask for confirmation.

**Answer:**

---

## Part 4: Proposed additions that touch the Phase 5 screens

All three are `Proposed`, so none is in force.

### Q20. `ADD-014`: delivery manifest

- **A.** Keep `Proposed`. Not part of Phase 5.
- **B.** Approve and add to P5.2.

**Answer:**

### Q21. `ADD-015`: staged execution with several agent roles

- **A.** Keep `Proposed`. Decide after the pilot.
- **B.** Approve, and add a separate work package after P5.2.

**Answer:**

### Q22. `ADD-013`: audit ledger as a resume brief for the next agent

- **A.** Keep `Proposed`. Decide in Phase 6, with the handoff work.
- **B.** Approve and add to P5.2.

**Answer:**

---

## Part 5: Phone checks (your results, no defaults)

Install the new APK **over** the current one. Do not uninstall first. Write `Pass`, `Fail` or `Not run`.

| # | Check | Result |
|---|---|---|
| C1 | After the update, the saved token and repository history are still there | Pass|
| C2 | After force-stopping and reopening, both are still there | Pass|
| C3 | A task part-way through setup keeps its progress after restart | Pass|
| C4 | **Remove token** removes it, and it stays removed after restart | Pass|
| C5 | After an Android backup and restore, the token does **not** come back | Pass|
| C6 | Without a token, unfinished tasks show that they are waiting for one | Pass|
| C7 | (After the Q3 fix) With a saved token, restarting resumes unfinished work | Pass|

APK version: Version 0.1.0-debug.44
Phone version: L55B
Android version: 10
Date: Wed 30, Dec 26

Phase 5 needs its own check later: switching between three tasks, restart, and sharing text into a chosen task.

- **Q23. Require that check before Phase 5 is `Done`?** **A.** Yes. **B.** No, leave it to P7.3.

**Answer:**

---

## Part 6: How to carry this out

### Q24. Delivery

- **A.** Separate pull requests: (1) Q3, Q8 and Q10 fixes with register updates, (2) P4.4, (3) P5.1, (4) P5.2, (5) P5.3. You merge each one.
- **B.** One pull request for Phase 4 and one for Phase 5. You merge each one.

**Answer:**

---

## Not covered here

- `PIR-008` and `PIR-012` (old contract and state models) wait for P6.6.
- `PIR-016` (no end-to-end device run) belongs to P7.3. A trial run now is still worth doing.
- RORG Phases 4 and 5 are a different plan.

## Sign-off

Signed by: the owner

Date: Wed 30, Dec 26

Conditions or notes:
