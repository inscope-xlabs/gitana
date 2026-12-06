# Integration guide — stage 7 (provisioning from the contract)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage provisions the task branch from the frozen contract and hands the instructions
to the agent.

**The host application has to do nothing new.** The integration of stage 6 applies
unchanged, and the wizard carries the new steps on its own.

---

## 1. What changed outside `bbranch/`

**Nothing.**

| File | What it does |
|---|---|
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/provision/ContractProvisioner.kt` | Creates the branch, writes the contract, the task sheet and the attached inputs onto it, and reads every file back |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/provision/TaskFileRenderer.kt` | Renders `contract.json`, `task.json` and `TASK.md` from the contract |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/provision/AgentHandoffPromptBuilder.kt` | The instructions for the agent, one for a tier A agent and one for a tier C agent |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/provision/OperationJournal.kt` | The journal of the external steps, so that a retry asks whether the step already succeeded |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/provision/ProvisionedTaskSection.kt` | The card that shows the branch, the checklist of the deliverables and the three actions of the handoff |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/ui/BuildBranchShare.kt` | The share sheet of the device, behind a port like the clipboard |

---

## 2. What the branch carries

The branch of the task is `bbranch/<task-id>`. It carries three files and the attached
inputs:

| Path | What it holds |
|---|---|
| `.bbranch/tasks/<task-id>/contract.json` | The contract, exactly as it was frozen. The digest of the copy is the digest of the contract that the operator approved. |
| `.bbranch/tasks/<task-id>/task.json` | The machine readable summary: the identifiers, the branch, the base commit, the revision of the layout, the files and the rules. |
| `.bbranch/tasks/<task-id>/TASK.md` | The instruction sheet: the objective, the table of the files, the checklist of the success criteria, the inputs and the rules. |
| `.bbranch/tasks/<task-id>/inputs/<path>` | The content of the attached inputs, with their digest recorded in the contract. |

**There is no `outputs/.gitkeep` and no fixed result path.** The files that the task
delivers are the files that the contract declares, at the paths that it declares.

---

## 3. The two instructions

The instructions depend on what the agent is able to do, and the answer of the fourth step
of the wizard decides it.

**Tier A — the agent runs git.** The instructions name the repository, the branch, the
base commit, the exact paths of the files, the commit and push instruction, and the
actions that are forbidden: merging, bypassing the checks, changing the policy, deleting
the branch, writing outside the approved write paths.

**Tier C — the agent can only reply with text.** The instructions carry the exact shape of
the envelope, with the paths of this task filled in:

```
--- BEGIN GITANA DELIVERY v1 ---
contract: build-task
contract_version: 1.1
contract_digest: <the digest of the contract>
task_id: <the task id>
execution_id: <the execution id>
manifest: {"files":[{"path":"src/main/kotlin/Hello.kt","media_type":"text/x-kotlin"}]}
--- FILE src/main/kotlin/Hello.kt ---
<the content of src/main/kotlin/Hello.kt>
--- END FILE src/main/kotlin/Hello.kt ---
--- END GITANA DELIVERY v1 ---
```

The `sha256` and the `size_bytes` of a file are **optional**: an agent that cannot
compute them leaves them out, and Gitana computes them itself (decision D3 of the
addendum).

---

## 4. The safeguards of the base POC

- **Read back.** Every file that was written is read back and compared, byte by byte.
- **No second branch.** A branch that already exists is kept, and the journal of the
  operation ids records the steps that already succeeded.
- **The token stays in memory.** It is never written into a task file, into the
  instructions or into a log.

---

## 5. What the operator sees

The review step of the wizard carries a **Provision the branch** button. After the
provisioning it shows the branch, the base commit, the revision of the task file layout,
the digest of the contract, the checklist of the deliverables (all *pending* until the
delivery arrives) and three actions:

- **Copy agent instructions** — the execution stands at `submitted` afterwards.
- **Share** — the same instructions for another application.
- **Mark agent started** — the execution stands at `accepted`, and at `running` after
  the operator marked the agent as working.

---

## 6. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries **205 unit tests**, all green, among them the 23 new tests of the
provisioning: the branch, the files, the read back, the journal, the duplicate protection
and the two instructions.

The manual demonstration is described in [../poc-runbook.md](../poc-runbook.md).
