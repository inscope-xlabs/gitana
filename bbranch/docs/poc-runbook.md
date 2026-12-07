# Build Branch — POC runbook

This runbook is required by the POC plan (section 11, deliverable 7) and by the addendum
(stage 5). It describes how the proof of concept is set up and how it is demonstrated,
and it is the document that the operator follows on the device.

The addendum changes the demonstration: the task is set up in the guided wizard, the
deliverables are declared one by one, and the delivery may arrive as a push of a
git-capable agent, a text envelope of a text-only agent (`structured_text_v1`), or a
unified diff patch (`unified_diff_v1`).

---

## 1. The test repository

Use a **private, disposable** repository that holds no valuable source code and no secret.
The Build Branch POC writes into it, and it deletes the branch of the task at the end.

Recommended settings of the repository:

- visibility: **private**
- default branch: whatever the repository already uses, for example `main`
- no required checks, no branch protection, no ruleset: the POC deletes the branch itself
- no secrets in the repository, no production data

## 2. The token

Use a **fine-grained personal access token** that is limited to that one repository:

| Permission | Why |
|---|---|
| Metadata: read | the app reads the default branch and its head commit |
| Contents: read and write | the app creates the branch, writes the task files, commits the delivery and deletes the branch |
| Administration: none | the app never changes the settings of the repository |

The token is pasted into the token field of the wizard. It is kept in memory only: it is
never written to a file, never written into a draft, never written into a task file, never
part of the agent instructions and never logged. **A draft never holds the token.**

The **external agent uses its own GitHub credentials**. The agent never receives the token
of the app.

## 3. The demonstration of the addendum

This is the acceptance demonstration of the addendum (stage 5). It is the gate of the
whole plan.

1. **Set up a three file task from a template in the wizard.**
   - Open Gitana, enter **Build Branch** and press **Set up a task**.
   - Step 1: write `owner/name`, paste the token and press **Test connection**. The
     screen answers that the repository is ready, with the default branch and the base
     commit.
   - Step 2: press the template **Multi-file feature**, write the title and the objective.
   - Step 3: keep the three files of the template, or add your own with **Add file**. The
     media type, the validator and the size cap are inferred from the extension.
   - Step 4: answer **It can only reply with text** (tier C).
   - Step 5: press **Publish contract** and read the digest.
   - *Target: under two minutes, without seeing or editing JSON.*
2. **Publish the contract; confirm the branch, the contract copy and the recorded digest.**
   - Press **Provision the branch**.
   - Confirm on GitHub that the branch `bbranch/<taskId>` exists and that it holds
     `.bbranch/tasks/<taskId>/contract.json`, `.bbranch/tasks/<taskId>/task.json` and
     `.bbranch/tasks/<taskId>/TASK.md`.
3. **Copy the tier C prompt and give it to a text only agent; mark the agent started.**
   - Press **Copy agent instructions** and give the text to an agent that has **no shell,
     no filesystem and no git**.
   - Press **Mark agent started**. The execution stands at `accepted` and then at
     `running`.
4. **Paste the agent's reply into Gitana; review the per-file results and the preview.**
   - Paste the answer of the agent into the intake field, or press **Paste from
     clipboard**.
   - Press **Check the delivery**.
   - The checklist shows one row per file with the state, the reason and the line of a
     problem. Press **Preview** to see the file tree and the contents. **Nothing was
     written yet.**
5. **Fix at least one deliberate error through the correction prompt.**
   - Let the agent write `outputs/result.md` instead of one of the declared files.
   - The check refuses the delivery with `REJECTED_CONTRACT_MISMATCH`.
   - Press **Build the correction prompt**, copy it and give it to the agent.
   - The agent answers again, and this time the check passes.
6. **Commit; confirm three files at the declared paths and the attestation trailer.**
   - Press **Commit to branch**. The files are written in **one** atomic commit.
   - Confirm on GitHub that the three files stand at the declared paths and that the
     commit message carries the trailers of the attestation:
     `delivery-transport`, `agent-id`, `envelope-digest`, `contract-digest`,
     `uploaded-by` and `capability-reason`.
7. **Re-paste the same envelope; confirm `ACCEPTED_NOOP`.**
   - Paste the same answer and check it again, then press **Commit to branch** once more.
   - The commit is idempotent: the operation id carries the digest of the delivery, and
     the second commit writes nothing and reports that it was already there.
8. **Collect, verify the archive, delete the branch, confirm it is gone, and confirm the
   files remain on the device.**
   - Press **Collect the files**. The app writes the files into the private storage of the
     app, writes the manifest of the artifacts and verifies the archive against it.
   - Press **Delete the task branch**. The button is only enabled after the archive was
     verified.
   - Confirm on GitHub that the branch is gone, and that the files are still in the app.
9. **Repeat once with a tier A agent that pushes directly, including one out-of-policy
   change that must be flagged.**
   - Set up a second task and answer **It can run git and push to GitHub**.
   - Let the agent push the files itself, and let it write **one file outside the approved
     write paths**.
   - Press **Check the changes of the agent**. The change that breaks the policy is shown
     as a violation and blocks the collection.
10. **Verify Tier C patch delivery (`unified_diff_v1`) against a pinned baseline.**
   - On Step 4 (**Agent capabilities**), choose **It can return a patch** (Tier C,
     `unified_diff_v1`).
   - Provision the branch so the baseline commit SHA is pinned on the contract and task branch.
   - Copy the Tier C patch prompt, generate or paste a standard unified diff (with
     additions, modifications, or policy-permitted deletions), or pick/share a `.patch` file.
   - Press **Validate patch**. Phase A admission checks UTF-8, limits, path policy, pinned
     baseline head, exact zero-fuzz context, and pinned validators **without modifying the branch**.
   - Inspect the per-file preview and diff dialog, noting the explicit notice that in-app
     validation is not a substitute for protected CI or a trusted backend and does not verify
     agent-claimed test runs.
   - Press **Apply patch to task branch** (Phase B) to create one atomic commit, verify the
     branch head, parent, tree, and written/deleted paths, then **Collect the files** and
     verify the local archive before **Delete the task branch** unlocks.

## 4. What the demonstration proves

**Android app → guided contract → GitHub task branch → agent without git → text envelope →
six checks → one atomic commit → verified archive → branch cleanup.**

And the second run: **the same bar for an agent that pushes itself**, because the
effective changes are checked against the same frozen policy.

## 5. Failure cases to try

| Case | What must happen |
|---|---|
| an empty repository, title or objective | the step cannot be left, and the reason is shown on the step that owns the field |
| a token without the contents permission | **Test connection** says that the token cannot write the contents and names the permission to add |
| no network | the failure is shown with a stable code and a retry is offered |
| a duplicate deliverable path | the path is refused, the comparison ignores the case |
| a deliverable in a denied location | the path is refused before the task can be published |
| an answer without the markers | the answer is refused with `REJECTED_MALFORMED` and the correction prompt asks for the exact shape |
| an answer that quotes another digest | the answer is refused with `REJECTED_CONTRACT_MISMATCH` |
| an answer with a file that was not declared | the answer is refused, and the correction prompt says what to remove |
| an answer whose file is too large | the answer is refused with `REJECTED_TOO_LARGE` |
| an answer whose content does not pass the validator | the answer is refused with the validator message and the line |
| the app is killed while the wizard is open | the draft is found again and the wizard continues on the step it was left on |
| the branch is deleted by hand before the collection | the reconciliation reports the branch as missing instead of showing a state that the provider contradicts |
| the archive cannot be verified | the branch stays, and the button **Delete the task branch** stays disabled |
| a unified diff targets a denied or outside-approved path, binary/symlink/rename, or fails exact-context zero-fuzz matching | Phase A admission rejects it (`PATCH_PATH_*`, `PATCH_BINARY_UNSUPPORTED`, `PATCH_MODE_UNSUPPORTED`, `PATCH_FORMAT_UNSUPPORTED`, or `PATCH_HUNK_CONFLICT`) with zero branch mutations |
| the task branch advances before patch validation or commit | Gitana rejects with `PATCH_BASELINE_STALE` or `PATCH_BRANCH_HEAD_RACE`, never silently rebasing or force-pushing |

## 6. The manual test record

The evidence of a successful run is written down in
[bbranch/docs/manual-test-record.md](manual-test-record.md). Fill it in with the branch
name, the commit of the agent, the digest of the collected files and the moment the
branch was deleted.
