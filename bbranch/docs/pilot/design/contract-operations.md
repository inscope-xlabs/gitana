# Contract operations (ADD-011, PLN-4)

**Status:** Complete for review (Phase 2 closeout, Q7 A). Sections 1 to 3 were written during P2.7; sections 4 to 7 close the list that PLN-4 left open. PLN-4 is met when the owner merges this file.  
**Rule:** each operation lists its pre-conditions, post-conditions and failure modes. Every statement was checked
against the code on `main` after #117 and #118; the test that covers it is named.

## 1. Freeze a guided-setup task (`TaskSetupViewModel.publish`)

| | |
|---|---|
| Pre-conditions | The task is not already frozen on a version older than 1.3. The contract has no `ContractValidator` issue, which includes at least one success criterion. A token is held and GitHub resolves it to an operator. The base commit is a valid SHA, or GitHub returns the head of the repository. |
| Steps | Verify the operator, resolve `base_sha`, write the document with `Btc13Mapper`, validate it as `BuildBranchContract`, store the canonical bytes and their SHA-256 together. |
| Post-conditions | `PublishedContract.contractJson` holds the BTC 1.3 bytes with `contract.profile = single_branch` and `created_by = github:<id>:<login>`. `digest` is the SHA-256 of those bytes. Rebuilding the contract in memory returns the stored bytes and digest (CON-7). |
| Failure modes | `LEGACY_READ_ONLY`: the task was frozen on 1.1. `CONTRACT_INVALID`: a rule or the schema refuses the contract. `OPERATOR_NOT_VERIFIED`: GitHub did not confirm the operator; nothing is stored and nothing is invented. `BASE_NOT_RESOLVED`: the head commit cannot be read. `CONTRACT_NOT_PUBLISHED`: `Btc13Mapper` refused (blank or malformed subject). |
| Tests | `TaskSetupViewModelTest` (published as 1.3 with a stable digest; not frozen without an operator; legacy opens read-only), `Btc13MapperTest`, `ContractValidatorTest` (success criterion). |

## 2. Freeze a dossier task (`FreezeGate`, gate F1)

| | |
|---|---|
| Pre-conditions | The token verifies to an operator and the contract's `created_by` is that operator's subject (`V31Workflow.freeze`, PIR-025). The contract is on the current version (`V31.CONTRACT_VERSION`, 1.3) and passes the 1.3 schema, `contract.profile = dossier` and the cross-field rules of `Btc12Validator`. |
| Post-conditions | The baseline record names `contract_schema_version = 1.3`. |
| Failure modes | Refused before the gates: no verifier configured, token not verified, `created_by` differs from the verified operator. `LEGACY_CONTRACT_VERSION`: the contract is on 1.2. `SCHEMA_VIOLATION` with field `contract.profile`: the profile is not `dossier`. Every other `Btc12IssueCode` as before. No baseline is written on any failure. |
| Tests | `V31WorkflowServiceTest` (creator mismatch refused; unverifiable token refused), `FreezeGateTest` (1.2 validates but cannot be frozen; `single_branch` refused; wrong version refused), `JsonSchemaTest`. |

## 3. Read a task frozen before 1.3

| | |
|---|---|
| Guided setup (1.1) | The stored bytes and digest are kept as they are. The task opens and shows its state; `publish` refuses with `LEGACY_READ_ONLY`. |
| Dossier (1.2) | `Btc12Contract.parse` and `Btc12Validator.validate` still read and check it against the 1.2 schema, so an in-flight task is not stranded. `FreezeGate` refuses to freeze it again. |
| Not done | Continuing a legacy task through an operator-confirmed new 1.3 revision (CON-5) is not built. Until then the way forward is a new task. |

## 4. Provision the contract onto the branch (`ContractProvisioner.provision`, `update`)

| | |
|---|---|
| Pre-conditions | A frozen `BuildTaskContract` that names a repository as `owner/name`. The base is `repository.base_revision`, or the head of the default branch when the contract names none. |
| Steps | Create the branch, or adopt an existing one. Write `contract.json`, `task.json`, `TASK.md`, the agent instructions file and the attached inputs. Read every file back and compare it with what was written. Every external step records its intent in the journal first, so a retry asks the journal instead of repeating the step. |
| Post-conditions | The branch carries the frozen contract byte for byte. The result lists the written paths, a `pending` entry for each required artifact, the contract digest and the handoff prompt, which names the head commit that holds the task files. |
| Adopting a branch | An existing branch is adopted only when its head is the base, or when every commit above the base is recorded in the journal for this task as a linear chain (RCV-2). A foreign head, an unrecorded commit, a merge commit, a cycle or a chain longer than 100 commits is refused and the branch is left untouched. A branch recorded as created but missing from the provider is refused. |
| Update (CON-7) | One atomic commit on the recorded head with every task file, deletions of removed inputs, a read-back, and a new handoff that states the old digest is void. Refused with `BRANCH_MISSING` or `BRANCH_HEAD_MISMATCH` when the live head is not the recorded one. |
| When an update is refused | `TaskUpdatePreconditions` refuses with `DELIVERY_COMMITTED` (a commit, a delivered or committed patch, a terminal phase, or a deleted branch), `UNFINISHED_OPERATION` (a pending intent, a started or outcome-unknown journal record, or provisioning or validation in flight), `BRANCH_HEAD_MISMATCH`, `BRANCH_MISSING` or `PROVIDER_UNREACHABLE`. In each case the way forward is a copy as a new task. |
| Failure modes | A file that the provider returns differently from what was written fails the provisioning with the path named. The token is never written to a file, the journal or a message. |
| Tests | `ContractProvisionerTest` (files written; intent first; contract on the branch is the frozen one; inputs with digest; no second branch; read-back mismatch; adopt at base; foreign branch refused; resume from the journal; unrecorded commit refused; atomic update with voided handoff; update refused when the head moved or the branch is missing), `OperationJournalTest`, `TaskFileRendererTest`, `AgentHandoffPromptBuilderTest`. |

## 5. Collect and check a delivery against the contract digest (`DeliveryPipeline.run`)

| | |
|---|---|
| Pre-conditions | The frozen contract and the text of the agent's answer. The check only reads. |
| Stages | 1 the envelope parses. 2 it quotes the contract version, the digest, the task id and the execution id of this task, delivers no file the contract does not declare, and delivers every required file. 3 each path is safe, is not denied, and lies inside the approved write paths. 4 each file and the whole delivery are inside their size caps. 5 a declared hash or size matches the bytes; an undeclared one is computed and recorded (D3). 6 every file passes the validators of its media type, and one failing file does not hide the others. |
| Post-conditions | Accepted only when no file failed. Each file carries its computed SHA-256, size and any failure line. Nothing reaches the branch until the operator presses Commit to branch. |
| Failure modes | `REJECTED_MALFORMED`, `REJECTED_CONTRACT_MISMATCH` (not retryable), `REJECTED_PATH_UNSAFE` (not retryable), `REJECTED_TOO_LARGE` (not retryable), `REJECTED_HASH_MISMATCH` and `REJECTED_VALIDATION_FAILED` (retryable). The first stage that fails stops the later stages, except stage 6. |
| Tests | `DeliveryPipelineTest` (accepted; no markers; no end marker; wrong closing name; other digest, task, execution and version; missing and undeclared files; outside and denied paths; too large; hash mismatch and match; validator failure with the line; one failure does not hide others; repeatable and writes nothing), `EffectiveDiffCheckerTest`, `GitDataCommitterTest`, and the `delivery/patch` tests for patch delivery. |

## 6. Dossier response gate (`ResponseGate.evaluate`)

| | |
|---|---|
| Pre-conditions | A submitted response, its issuance record and the frozen dossier identity. |
| Checks | R1 the response descends from the recorded issue base. R2 changed paths lie in the roots the response may write in. R3 the exit report exists and fits the schema. R4 the deliverables are complete and fit the enabled delivery mode. R5 every patch parses and applies to the declared base. R6 the result is allowed by the path and operation policy. R7 no secret, binary, oversized file, traversal or symlink escape. R8 issuance, branch, ancestry and metadata agree. R9 the inherited dossier is the frozen one. R10 the budgets are respected. |
| Post-conditions | `accepted` only when there is no failure. The outcome lists the failing gates and the facts the gate proved. A missing, invalid or ambiguous fact is a refusal. |
| Tests | `ResponseGateTest` (valid response passes; base not inherited; outside the roots; dossier changed; missing, mismatched and incomplete exit report; patch does not apply; patch outside approved paths; credential in a patch; response too large; proven facts recorded), `ResponseIsolationTest`. |

## 7. Transfer gate (`TransferGate.evaluate`)

| | |
|---|---|
| Pre-conditions | An accepted response and an operator sign-off. |
| Checks | T1 a valid, authenticated operator sign-off exists for the exact submitted SHA. T2 the required dependencies are in an allowed terminal state. T3 the transfer lock is held and the task head has not changed. T4 only accepted, validated deliverable content moves; reports and the dossier do not. T5 the frozen dossier identity is unchanged. T6 the transfer record links response, prior head, resulting head, sign-off and validation. T7 the task after the transfer passes the integrity and acceptance checks. |
| Post-conditions | The accepted content and the trusted ledger are in the task branch, the dossier is unchanged, and a record of the transfer exists. |
| Failure modes | A sign-off that is missing, rejects, is bound to another response, has no verified identity, comes from an operator who may not sign off, or rejects without a reason. A lock not held, a head that moved, an incomplete dependency, or a path the gate did not approve. An induced conflict is recorded and routed for an explicit resolution. A stale but valid response is revalidated, not refused for being stale. |
| Tests | `TransferTest`, `DependencyModelTest`, `FileOperatorDirectoryTest`. |

## 8. Legacy migration (`LegacyStorageMigrator.migrate`, P2.6)

| | |
|---|---|
| Rules | MIG-2 records stay unverified until the provider confirms them. MIG-3 the migration is idempotent and resumable. MIG-4 an unreadable source is reported and preserved, never deleted. §14.2 an imported task is never more advanced than its evidence. ATT-5 a completion report never yields `VALIDATED`. |
| Behaviour | A task waiting for an agent gets no attempt. A collected or finished task gets an attempt in `SUBMITTED`, never `SIGNED_OFF`. A branch is `OWNED` when the app's own state or the journal shows its creation and `UNVERIFIED` otherwise, with a warning. Unreadable and mismatched sources are preserved and reported. Findings that name no task go to the ledger under the subject `migration`, capped and without duplicates. The completion marker is written only when no source is preserved and no ID collides, so a repaired source is imported on the next run. |
| Not run yet | Nothing calls `migrate` outside the migration package. P3.5 will run it, and its upgrade test from a populated old install is a Phase 3 gate. |
| Tests | `LegacyStorageMigratorTest` (clean import; preserved sources; no attempt for a waiting task; unverified branches; repair and re-run; clean run writes the marker), changed in #138. |

## 9. The proof-of-concept prompt builder (`AgentPromptBuilder`)

`AgentPromptBuilder` serves the proof-of-concept flow (`BuildBranchCoordinator`). Its prompt text is accurate for that flow: one output file, nothing else written, no merge, no branch deletion, no change to the contract or instruction file, and no request for the app's credentials. It does not mention BTC 1.3, and it writes a contract of its own, `build-task` version `1.0`, with a single output file, `outputs_only` delivery and `max_attempts` 1. That file is not a BTC 1.3 document and has no digest field that the 1.3 reader accepts.

This is a difference of scope, not a wording error: the BTC 1.3 handoff is `AgentHandoffPromptBuilder` (section 4). Nothing was changed in this package. The decision about whether the proof-of-concept flow keeps its own contract or moves to 1.3 belongs to P6.3. Until then the two builders must not be described as one flow.

## 10. Deviation from design §7, step 4

`BuildTaskContract` and `Btc12Contract` are still in use. `BuildTaskContract` remains the in-memory model of the
original flow and carries the frozen 1.3 bytes in `frozenJson`; `Btc12Contract` is the document reader of the dossier
flow and now reads 1.3. They have not become legacy-only readers. Removing them means moving about 57 call sites to
`BuildBranchContract` and is not part of this package. The owner should decide whether that is P2.7 or later work.
