# Build Branch pre-phase: workflow merge plan

For: the AI Studio agent. Baseline: `main` at `67c33db` (after PR #120). Owner decision dated 2026-12-16.

## Goal

- The **wizard** creates and edits a task. Its last step ends with one button.
- A **task screen** handles everything after provisioning.
- The **home screen** is a list of tasks with one **Create task** button.

Paths below are under `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/` unless they start with `app/` or
`bbranch/`.

## Rules for every stage

Stages here are delivery stages of this plan, not Coding Standards stages.

1. Do all requested stages in order, one commit series per stage on `main`. Do not stop between stages unless the
   instruction is scoped or a required stop applies ([Coding Standards](../../../docs/Coding%20Standards.md)).
2. Commits to `main` do not start a build. The owner runs **Build Debug APK** (manual dispatch). Until a stage has a
   passing run and device check, report it as unverified; this does not block later stages.
3. Read `bbranch/AGENTS.md` and `bbranch/docs/pilot/AGENTS.md` first. In Stage 1, record this decision in
   `bbranch/docs/pilot/decision-register.md`: parts of P3.3, P5.1, P5.2 and P5.3 are pulled forward.
4. Move proven code; do not rewrite it. Keep existing test tags. Move tests with the controls; delete none without
   saying which test replaces it.
5. New screens and actions take a `taskId`. Nothing on the task screen reads "the current draft".
6. Do not change the delivery checks, path policy, contract format or the v3.1 flow.

## Stage 1: save the provisioned task (PIR-003)

No visible change except that progress survives a restart.

- Wire `data/database/BuildBranchDatabase` into `di/BuildBranchGraph`. Nothing builds it today.
- Schema version 2 with an explicit migration from 1, and export the schema to `bbranch/schemas/`.
  - Add `record_version` to `tasks`.
  - Store the fields of `ProvisionedTask` that have no column (handoff prompt, written paths, deliverable status,
    branch head SHA, state).
- Save after: provision, mark started, validate, commit or apply, collect, delete branch.
- Save the delivery text or admitted patch text, commit SHA, attestation and archive result. On reload, re-validate
  a saved delivery that was not committed; do not trust a saved "accepted" flag.
- Add `application/ProvisionedTaskRepository`, the only writer. An update names the expected `record_version` and
  fails on a mismatch.
- Store phases by pilot name (`ACTIVE`, `COLLECTING`, `COMPLETE`, `ABORTED`). Derive the labels **Draft**,
  **Provisioned**, **Submitted**, **Committed** for the screen.
- Never store a token.

**Tests:** provision A, then B, recreate the repository object, read A unchanged; stale version refused; migration 1→2.
**Device:** provision, force-stop the app, reopen; the handoff and status are still there.

## Stage 2: the task screen, and a clean step 5

**Step 5 (Review) keeps only:** the problems list, the summary, **View contract**, **Back**, **Provision task**.

**Provision task** does freeze then provision, then closes the wizard and opens the task screen. Today
`provision()` does not freeze: without a prior **Publish** it writes an unfrozen contract. Remove the Publish and
Finish buttons and their help texts.

- If freeze or provision fails, stay on step 5 and show one error.
- Any edit after a failed attempt clears `publishedDigest`, so that the old frozen bytes are not reused.

**New:** `ui/task/TaskScreen.kt` and `TaskViewModel.kt`, keyed by `taskId`, reading the Stage 1 repository. Move the
delivery actions out of `setup/TaskSetupViewModel` with their logic unchanged. The task screen uses the **stored
frozen contract**, never one rebuilt from the draft.

Header: title, repository, status label, **one primary button** for the next action, **Close**.

| Status | Primary button |
|---|---|
| Provisioned | Copy handoff |
| Delivery pasted or loaded | Check delivery |
| Check passed | Commit |
| Committed | Collect files |

| Tab | Holds (from today's step 5) |
|---|---|
| Handoff | Copy, share, open branch, mark agent started |
| Delivery | Transport choice, paste or file, check, correction prompt, commit or apply, clear |
| Details | Deliverables and their status, contract, digest, attestation, access check (Tier A), collect, delete branch |

Delete branch stays disabled until the archive is verified, and asks for confirmation.

Host: add a task destination carrying `taskId` in
`app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt`. Shared text goes to the open
task; if none is open, ask which task. Never apply it to the last one. Record the host edit in
`bbranch/docs/integration/17-workflow-merge.md`.

**Tests:** step 5 shows one primary action; each status shows its button; patch and text delivery tests pass on the
new screen; input for task A never reaches task B.
**Device:** create, provision, copy, paste a diff, check, apply, collect.

## Stage 3: home list and single entry

- Replace the home screen content with a `LazyColumn` of drafts and provisioned tasks: title, repository, status,
  newest first. **Create task** is pinned at the bottom.
- A draft opens the wizard; a provisioned task opens the task screen.
- **Close** on every wizard step returns home and keeps the draft.
- **Discard draft**, with confirmation (`deleteDraft` exists but no screen calls it). It removes only the local draft.
- Show a published draft that was never provisioned as a draft.

**Tests:** list contents and routing; close keeps the draft; discard removes only that draft.

## Stage 4: edit and update

- Draft: the wizard edits it, and step 5 says **Provision task**.
- Provisioned task: **Edit task** opens the wizard on a copy of the frozen values. Repository is read-only, and step 5
  says **Update task**. Closing without updating changes nothing.
- **Update task** creates a new contract revision (CON-7) in `contract_revisions`, rewrites the task files on the same
  branch, and issues a new handoff that states the old one is void.
- Refuse the update when the delivery is committed, an operation is unfinished, or the branch head is not the one
  recorded. Offer **Copy as new task** instead.
- A delivery prepared against an earlier revision is rejected.

**Tests:** revision 2 keeps revision 1; old digest refused; each refusal case.

## Stage 5: retire the no-wizard form

- Remove the create form from `ui/BuildBranchScreen`.
- A task made by the old form stays in the list and can still be collected and have its branch deleted. Keep
  `workflow/` until then.
- The single-document template covers the old use.

**Tests:** an old saved task appears and opens.

## Out of scope

Full transition rules (P3.1), recovery and reconciliation (P4), background work, v3.1, legacy migration cut-over,
deleting provisioned tasks (P6.5). When migration is wired later, it must work with rows already in the database.

## Final report

For each stage: commit SHAs, files changed, tests run and not run, and anything that differs from this plan.
