# Build Branch Unified Pilot: On-Device Migration Inventory (P0.5)

**Work package:** P0.5 (`implementation-plan.md` §3)  
**Governing sources:** Specification v2 §14 (`unified-build-branch-pilot-architecture-specification-v2.md`), Addendum `ADD-002` (`addendum-register.md`), Issues `PIR-001`..`PIR-013` (`issues-register.md`)  
**Requirements addressed:** `MIG-1`..`MIG-6` (specifically `MIG-4`), `PER-2`..`PER-6`, `PR-6`, `PR-7`  
**Verified against codebase:** `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/` at `0737a0b` (including P2.3 and P2.4)  
**Date:** 2026-12-14

---

## 1. Purpose and Scope

This inventory accounts for every on-device store, file path, directory layout, serialization format, writer, reader, and operation journal entry type in `:bbranch` (`bb:`), confirmed directly against the Kotlin source code. It serves as the authoritative input for Phase 2 storage and migration work (`P2.2`–`P2.6`) and closes the inventory deliverable of `P0.5`.

All file-backed `:bbranch` stores are wired in `di/BuildBranchGraph.kt` and `di/V31Graph.kt` under `context.applicationContext.filesDir`:

```text
<filesDir>/bbranch/
├── task/
│   └── task.txt                                  (FileTaskRecordStore - PoC single task)
├── artifacts/
│   └── <taskId>/
│       ├── <attemptId>__<fileName>.record        (FileTaskRecordStore - artifact metadata, P2.3+)
│       └── <fileName>.record                     (the same, written before P2.3)
├── <taskId>/
│   ├── <attemptId>/<fileName>                    (FileArtifactStore - raw collected bytes, P2.3+)
│   └── <fileName>                                (the same, written before P2.3)
├── drafts/
│   └── <draftId>.json                            (FileTaskSetupDraftStore)
├── contracts/
│   └── <taskId>.json                             (FilePublishedContractStore)
├── templates/
│   └── <templateId>.json                         (FileTemplateStore)
├── repositories/
│   └── history.json                              (FileRepositoryHistoryStore)
├── operations/
│   ├── <operationId>.done                        (FileOperationJournal - completions & candidates)
│   └── <operationId>.intent                      (FileOperationJournal - P1.2 pre-call intents)
├── archive/
│   └── <taskId>/
│       ├── <attemptId>/manifest.json             (VerifiedArchive - manifest, P2.3+)
│       ├── <attemptId>/files/<path>              (VerifiedArchive - archived file bytes, P2.3+)
│       ├── manifest.json                         (written before P2.3)
│       └── files/<path>                          (written before P2.3)
└── v31/
    ├── trusted-records.jsonl                     (FileTrustedRecordStore - hash-chained ledger)
    └── operators.json                            (FileOperatorDirectory - operator roles)
```

> **Path-layout hazard confirmed in code:** `BuildBranchGraph` passes `File(appContext.filesDir, "bbranch")` as `rootDirectory` to **both** `FileTaskRecordStore` and `FileArtifactStore`. `FileTaskRecordStore` puts `.record` metadata under `bbranch/artifacts/<taskId>/`, whereas `FileArtifactStore` writes payload bytes directly under `bbranch/<taskId>/` (matching §14.1's wording `artifacts/<taskId>/*.record` and `<taskId>/` files). When scanning `filesDir/bbranch/` for `<taskId>/` payload folders, migration (`P2.6`) MUST ignore the fixed sibling directories (`task`, `artifacts`, `drafts`, `contracts`, `templates`, `repositories`, `operations`, `archive`, `v31`).

---

## 2. Complete Store Inventory

| # | Store / Class (`bb:`) | On-Device Path (`<filesDir>/bbranch/...`) | Format | Writers | Readers | Migration Treatment (§14.1, ADD-002) |
|---|---|---|---|---|---|---|
| 1 | `FileTaskRecordStore` (`storage/TaskRecordStore.kt`) | `task/task.txt` | Key-value UTF-8 text (`\`, `\n`, `\r` escaped) | `BuildBranchCoordinator` (`createTask`, `collectOutput`, `deleteTaskBranch`) via `saveTask` / `clearTask` | `BuildBranchCoordinator` (`resumeTask`) via `loadTask` | Import as one `single_branch` task; map `lifecycle` via §14.2 (`MIG-1`, `MIG-4`, `MIG-5`). Single-slot only (`PIR-001`). |
| 2 | `FileTaskRecordStore` (`storage/TaskRecordStore.kt`) | `artifacts/<taskId>/[<attemptId>__]<fileName>.record` | Key-value UTF-8 text (`\`, `\n`, `\r` escaped) | `BuildBranchCoordinator.collectOutput` via `saveArtifact` | `BuildBranchCoordinator.collectedArtifacts` via `listArtifacts` | Import artifact metadata; pair with the bytes at `localPath` and verify `sizeBytes` and `sha256`; flag mismatches (`MIG-4`). |
| 3 | `FileArtifactStore` (`storage/ArtifactStore.kt`) | `<taskId>/<attemptId>/<fileName>` (before P2.3: `<taskId>/<fileName>`) | Raw binary / UTF-8 file bytes | `BuildBranchCoordinator.collectOutput` via `save` | `BuildBranchCoordinator.readCollected` via `read`, `list` | Verify size and SHA-256 against `.record` (and index unreferenced files under `<taskId>/` for operator attention); preserve source bytes (`MIG-5`). |
| 4 | `FileTaskSetupDraftStore` (`setup/TaskSetupDraftStore.kt`) | `drafts/<id>.json` | JSON (`TaskSetupDraftCodec`) | `TaskSetupViewModel` (`save`, `delete`) | `TaskSetupViewModel` (`list`, `load`), `BuildBranchViewModel` (`list`) | If `published_digest` blank: import as `DRAFT`. If `published_digest` non-blank: derive phase/state per §14.2 from published contract, journal, and provider (`MIG-2`). |
| 5 | `FilePublishedContractStore` (`setup/PublishedContractStore.kt`) | `contracts/<taskId>.json` | JSON wrapper containing `contract_json` (canonical BTC 1.1) and `digest` | `TaskSetupViewModel` (`save`) | `TaskSetupViewModel` (`load`, `list`) | Import `contract_json` bytes and `digest` verbatim (`CON-1`, `CON-2`, `MIG-1`); never re-serialise or recompute to alter stored digests. |
| 6 | `FileTemplateStore` (`setup/TaskTemplates.kt`) | `templates/<id>.json` | JSON | `TaskSetupViewModel` (`save`, `delete`) | `TaskSetupViewModel` (`list`) | Leave in place (§14.1); custom templates are configuration/reference data, not task state. |
| 7 | `FileRepositoryHistoryStore` (`setup/RepositoryHistoryStore.kt`) | `repositories/history.json` | JSON (`{"version": 1, "repositories": [...]}`; reads legacy files missing `version` as v1; max 20 entries; case-insensitive `owner/name` deduplication) | `TaskSetupViewModel.recordRepository` (`record`, `delete`) | `TaskSetupViewModel` (`load`, `reloadHistory`) | Leave in place (§14.1); atomic temp+sync+move writes; preserves unreadable files as `history.json.corrupt-<stamp>` / `unsupported-<stamp>` before any repair write. |
| 8 | `FileOperationJournal` (`provision/OperationJournal.kt`) | `operations/<operationId>.done` | UTF-8 plain text detail string | `BuildBranchCoordinator`, `ContractProvisioner`, `PatchApplicationService`, `GitDataCommitter`, `ResponseBranchProvisioner` | `ContractProvisioner`, `PatchApplicationService`, `GitDataCommitter`, `GitHubTransferCommitter`, `GitHubDeliveryBranchCommitter` | **Per ADD-002:** classify by detail string (see §4). Never assume all `.done` files mean success (`PIR-009`). |
| 9 | `FileOperationJournal` (`provision/OperationJournal.kt`) | `operations/<operationId>.intent` | Key-value UTF-8 text prefixed with `INTENT:<operationType>` | `BuildBranchCoordinator`, `ContractProvisioner`, `GitDataCommitter`, `PatchApplicationService`, `ResponseBranchProvisioner` | `FileOperationJournal` (`intent`, `pendingIntents`); deleted when `record()` writes `.done` | **Per ADD-002:** import any remaining `.intent` (without superseding `.done`) as `OUTCOME_UNKNOWN` and reconcile (`RCV-1..RCV-5`). |
| 10 | `VerifiedArchive` (`delivery/VerifiedArchive.kt`) | `archive/<taskId>/<attemptId>/` (before P2.3: `archive/<taskId>/`), holding `manifest.json` and `files/<path>` | JSON manifest (`ArtifactManifest`) + raw file bytes | `TaskSetupViewModel` via `VerifiedArchive.archive` | `TaskSetupViewModel` via `VerifiedArchive.verify` | Index `manifest.json` entries and verify each referenced file on disk exists with matching `size_bytes` and `sha256` (§14.1). |
| 11 | `FileTrustedRecordStore` (`v31/records/TrustedRecordStore.kt`) | `v31/trusted-records.jsonl` | UTF-8 JSON Lines (`.jsonl`), SHA-256 hash-chained (`GENESIS = "0"*64`) | `V31Graph` services (`V31WorkflowService`, `V31Ledger`, `SignOffAuthority`, `RebuildAuthority`, `TransferExecutor`, `DeliveryManager`, `ResponseSubmissionRegistry`, `CredentialRevocationRegistry`) | `V31Ledger`, `AuditChainReconstructor`, `SignOffStore`, `ResponseSubmissionRegistry`, `CredentialRevocationRegistry`, `TrustedRecordChain` | **Not rewritten.** Verify hash chain (`TrustedRecordChain.verify`) and project into Room (`P2.5`, `PER-2`..`PER-6`). Flag broken/truncated chains or unreadable lines (`MIG-4`). |
| 12 | `FileOperatorDirectory` (`v31/transfer/FileOperatorDirectory.kt`) | `v31/operators.json` | JSON (`{"version":"1","operators":[...]}`) | `V31WorkflowService.grantOperator` (via `OperatorAdministration.grant`) and host setup via `BuildBranchGraph.operatorDirectory` | `V31WorkflowService`, `SignOffAuthority`, `RebuildAuthority` | Leave in place (§14.1). Fail closed if file is corrupt/unparseable. |

### 2.1 Non-Disk / Framework / Bundled Stores in `bb:` (Accounted For, Nothing to Migrate from Disk)

Confirmed via exhaustive scan of `bbranch/src/main` and `app/src/main`:

- **The P2.2 Room database is the migration target, not a source.** No graph opens it yet; `BuildBranchGraph` still wires `FileOperationJournal`.
- **Encrypted GitHub credential (`ADD-004` / `P4.0`, `github/SecureTokenStore.kt`, `github/PersistentGitHubTokenSource.kt`):**
  - Path: `<noBackupFilesDir>/bbranch/credentials/github_token.enc` (excluded from Auto Backup and D2D transfer by Android `noBackupFilesDir`, `android:allowBackup="false"`, `app/src/main/res/xml/backup_rules.xml`, and `app/src/main/res/xml/data_extraction_rules.xml`).
  - Encryption: non-exportable Android Keystore `AES/GCM/NoPadding` 256-bit key (`bbranch_github_token_aes_gcm_v1`), randomized 12-byte IV, 128-bit tag, AAD `"bbranch:github_token:v1"`, binary record header `"BGTK"` + version `1`. No plaintext fallback; unreadable/invalidated records fail closed (`CredentialStatus.UNREADABLE`) without silent deletion.
  - Legacy upgrade note: no earlier release persisted a GitHub token, so there is no legacy credential on disk to migrate.
  - Test/preview helper: `InMemoryGitHubTokenSource` remains in `github/GitHubPort.kt` for unit tests and Compose previews only and is NOT wired in `BuildBranchGraph`.
- **`InMemoryTransferLock`** (`v31/transfer/TransferLock.kt`, wired in `V31Graph`): per-task transfer lock map in memory only until `P4.3`.
- **`TaskSetupUiState`** (`setup/TaskSetupModels.kt`, `setup/TaskSetupViewModel.kt`): runtime state (`provisioned`, `taskState`, `deliveryOutcome`, `attestation`, `commitSha`, `patch*`) is in memory only (`PIR-003`).
- **`SavedStateHandle` (Android Jetpack SavedState, transient process-death UI bundle only):**
  - `BuildBranchViewModel`: `bbranch.repository`, `bbranch.title`, `bbranch.objective`, `bbranch.outputFileName` (never holds token).
  - `TaskSetupViewModel`: `bbranch_setup_draft`, `bbranch_setup_step` (never holds token).
  - `V31OperatorScreen`: `operatorToken` via `remember { mutableStateOf("") }` (not persisted).
- **Bundled read-only resources:** `bbranch/build.gradle.kts` packages `docs/build-branch/v3.1/schemas` (`V31Schemas.kt`) and `bbranch/src/main/resources/btc-1.3.schema.json` (`BuildBranchContract.kt` via `P2.1`) as classpath resources; read-only and never mutated on device. (`BuildBranchContract` is additive in `P2.1` with `:bbranch` depending on `:task:contract`; it performs no disk I/O.)
- **Backup boundary (`app/src/main/AndroidManifest.xml`):** `android:allowBackup="false"`, plus `backup_rules.xml` and `data_extraction_rules.xml` exclude all domains (`root`, `file`, `database`, `sharedpref`, `external`).

---

## 3. Exact File Formats & Schema Details

### 3.1 `task/task.txt` (`FileTaskRecordStore`)
UTF-8 newline-delimited `key=value` text. Keys use `\` -> `\\`, `\n` -> `\n`, `\r` -> `\r` escaping:
- `taskId`, `executionId`, `owner`, `name`, `branch`, `title`, `objective`, `outputFileName`, `baseCommitSha`
- `lifecycle`: `BuildBranchLifecycle` (`DRAFT`, `CREATING`, `READY_FOR_AGENT`, `WAITING_FOR_AGENT`, `OUTPUT_AVAILABLE`, `COLLECTED`, `CLEANUP_PENDING`, `COMPLETE`, `FAILED`)
- `repositoryState`: `RepositoryState` (`ABSENT`, `BRANCH_CREATED`, `BRANCH_UPDATED`, `BRANCH_DELETED`)
- `deliveryState`: `DeliveryState` (`NOT_REQUIRED`, `PENDING`, `DELIVERED`, `FAILED`)
- `contractDigest`, `createdAtMillis` (`Long`)

**Corrupt/parse notes (`MIG-4`):** Lines without `=` are ignored; an empty key map returns `null`. Unknown enum names silently fall back to defaults (`DRAFT`, `ABSENT`, `NOT_REQUIRED`) in legacy `loadTask()` — migration `P2.6` should parse strictly and flag unrecognised enum values rather than silently downgrading them. Note non-atomic `writeText` (no temp-file rename).

### 3.2 `artifacts/<taskId>/<fileName>.record` (`FileTaskRecordStore`)
UTF-8 newline-delimited `key=value` text (same escaping as `task.txt`):
- `taskId`, `attemptId` (absent before P2.3), `fileName`, `localPath` (absolute path), `sizeBytes` (`Long`), `sha256` (lowercase hex), `collectedAtMillis` (`Long`).
- **Corrupt/parse notes (`MIG-4`):** Verify `sizeBytes` and `sha256` against the file at `localPath`. If the app container path moved, look for the same relative path under `<filesDir>/bbranch/`.
- **Before P2.3:** a record without `attemptId` belongs to the attempt `executionId` of its task in `task/task.txt`. If no task matches, import it flagged for the operator; never guess (`MIG-4`). The current app cannot open these files (`PIR-022`).

### 3.3 `drafts/<id>.json` (`FileTaskSetupDraftStore`)
JSON object produced by `TaskSetupDraftCodec`:
- Top-level keys: `id`, `execution_id`, `template_id`, `repository`, `title`, `objective`, `description`, `success_criteria` (`string[]`), `deliverables[]` (`path`, `required`, `description`, `media_type`, `validator`, `encoding`, `max_bytes`), `inputs[]` (`id`, `path`, `content`, `digest`), `capability`, `execution` (`max_duration_seconds`, `max_attempts`), `transport` (`allowed`, `preferred`, `fallback_order`), `policy` (`approved_write_paths`, `denied_paths`), `advanced_open` (`boolean`), `step` (`SetupStep.wireName`: `repository`, `task`, `deliverables`, `capabilities`, `review`), `published_digest`, `updated_at_millis` (`Long`).
- **Corrupt/parse notes (`MIG-4`):** Legacy `readDraft` uses `runCatching { ... }.getOrNull()`, silently hiding malformed JSON. Migration `P2.6` MUST catch parse errors, report the offending filename, and preserve the file.

### 3.4 `contracts/<taskId>.json` (`FilePublishedContractStore`)
JSON object:
- Keys: `task_id`, `repository`, `branch`, `title`, `contract_json` (canonical BTC 1.1 JSON string), `digest` (SHA-256 hex of `contract_json`), `published_at_millis` (`Long`).
- **Invariant (`CON-1`, `CON-2`, `MIG-1`):** Verify `sha256Hex(contract_json.toByteArray(UTF_8)) == digest` during migration and flag mismatches without modifying `contract_json` or `digest`.

### 3.5 `archive/<taskId>/[<attemptId>/]manifest.json` & `files/...` (`VerifiedArchive`)
JSON object (`ArtifactManifest`):
- `version`: `"1"`
- `artifacts`: array of objects with `artifact_id`, `path`, `media_type`, `size_bytes`, `sha256`, `execution_id`, `validation`, `archive_location` (absolute path of the archived file), `archive_status` (`"stored"`).
- **Two layouts:** P2.3 added the attempt folder. Older archives sit directly in `archive/<taskId>/`; each entry carries `execution_id`, which is the attempt. Skip `*.tmp` files left by an interrupted write, here and in the artifact folders.

### 3.6 `v31/trusted-records.jsonl` (`FileTrustedRecordStore`)
UTF-8 JSON Lines (`.jsonl`). Each non-blank line is a JSON object:
- Fields: `id` (`"rec-" + sha256Hex("$kind$recordedAt$previous")[0..15]`), `kind`, `payload` (JSON value), `recorded_at` (ISO/RFC-3339 timestamp string), `previous_hash` (64 hex chars; `GENESIS = "0".repeat(64)`), `hash` (`TrustedRecord.hashOf(id, kind, payload, recordedAt, previousHash)`).
- **All 17 `kind` values confirmed in code:**
  - `task-baseline` (`TaskBaselineRecord.KIND`)
  - `response-issuance` (`V31Ledger.ISSUANCE_KIND`)
  - `response-submission` (`ResponseSubmissionRegistry.KIND`)
  - `validation` (`ValidationRecord.KIND`)
  - `sign-off` (`SignOffRecord.KIND`)
  - `operator-identity` (`SignOffRecord.IDENTITY_KIND`)
  - `transfer` (`TransferRecord.KIND`)
  - `transfer-conflict` (`TransferRecord.CONFLICT_KIND`)
  - `transfer-failure` (`TransferRecord.FAILURE_KIND`)
  - `credential-issued` (`CredentialRevocationRegistry.ISSUED_KIND`)
  - `credential-revoked` (`CredentialRevocationRegistry.REVOKED_KIND`)
  - `response-state` (`CredentialRevocationRegistry.RESPONSE_STATE_KIND`)
  - `delivery-rebuild-auth` (`RebuildAuthorization.KIND`)
  - `delivery-stale-main` (`StaleMainRecord.KIND`)
  - `delivery` (`DeliveryRecord.KIND`)
  - `delivery-conflict` (`DeliveryRecord.CONFLICT_KIND`)
  - `operator-grant` (`V31WorkflowService.OPERATOR_GRANT_KIND`)
- **Corrupt/chain notes (`PER-4`, `MIG-4`):** Truncated trailing line or malformed JSON line causes `FileTrustedRecordStore.all()` to throw; `TrustedRecordChain.verify()` detects broken `previous_hash`, hash mismatch, or missing `GENESIS`. Projection (`P2.5`) must keep `trusted-records.jsonl` untouched and surface chain/parse errors cleanly.

### 3.7 `v31/operators.json` (`FileOperatorDirectory`)
JSON object:
- `version`: `"1"`
- `operators`: array of `{"subject": "<provider>:<id>:<login>", "roles": ["SIGNER", "RESOLVER"]}`.
- Empty/absent file grants zero roles; malformed JSON throws `IOException` (fail closed).

---

## 4. Operation Journal Inventory & `ADD-002` Classification

All journal files live under `<filesDir>/bbranch/operations/` (`FileOperationJournal`, `provision/OperationJournal.kt`). Every `operationId` must be non-blank and free of `/`, `\`, and `..`.

### 4.1 Pending Intent Files (`operations/<operationId>.intent`)

Introduced in `P1.2` (`OperationJournal.recordIntent`). Deleted when an outcome is written to `<operationId>.done`. A retry of a failed or unknown operation removes that `.done` file.

Format (UTF-8 lines, escaped `\`, `\n`, `\r`):
```text
INTENT:<operationType.wireName>
operationId=<id>
taskId=<taskId>
operationType=<wireName>
repository=<owner/name>
branch=<branchName>
baseSha=<sha>
recordedAtMillis=<long>
```

| Writer | `operationId` pattern | `OperationType` | `ADD-002` Migration Classification |
|---|---|---|---|
| `BuildBranchCoordinator.createTask` | `create-task-<taskId>` | `CREATE_BRANCH` (`create_branch`) | `OUTCOME_UNKNOWN` (reconcile against provider) |
| `ContractProvisioner.createBranch` | `provision-<taskId>-branch` | `CREATE_BRANCH` (`create_branch`) | `OUTCOME_UNKNOWN` (reconcile against provider) |
| `GitDataCommitter.commit` (`createBranchIfMissing = true`) | Caller `operationId` (e.g. `delivery-<taskId>-<targetHeadSha>-<responseIds>`) | `CREATE_BRANCH` (`create_branch`) | `OUTCOME_UNKNOWN` (reconcile against provider) |
| `ResponseBranchProvisioner.issue` | `issue-response-<taskId>-<responseId>-branch` | `CREATE_BRANCH` (`create_branch`) | `OUTCOME_UNKNOWN` (reconcile against provider) |
| `ContractProvisioner.createBranch` (adoption) | `provision-<taskId>-branch` | `CREATE_BRANCH` | `OUTCOME_UNKNOWN` (reconcile) |
| `ContractProvisioner.writeFile` | `provision-<taskId>-write-<path>` | `WRITE_FILE` (`write_file`) | `OUTCOME_UNKNOWN` (reconcile) |
| `GitDataCommitter.commit` (existing branch) | Caller `operationId` | `COMMIT` (`commit`) | `OUTCOME_UNKNOWN` (reconcile) |
| `PatchApplicationService.apply` | `patch-commit-<taskId>-<executionId>-<payloadSha256>` | `COMMIT` (`commit`) | `OUTCOME_UNKNOWN` (reconcile) |
| Unparseable / unknown header `.intent` file | any `*.intent` | unknown | Flagged for operator attention; never assumed successful (`MIG-4`) |

### 4.2 `.done` Files (`operations/<operationId>.done`) — Every Writer & Detail Format

Per `ADD-002` (replaces §14.1 `operations/*.done` row), **nothing is assumed successful by filename alone** (`PIR-009`). Each `.done` file's text content MUST be classified as follows:

| # | Writer (`bb:`) | `operationId` Pattern | Exact Detail String Format on Disk | Meaning | `ADD-002` Classification |
|---|---|---|---|---|---|
| 1 | `PatchApplicationService.apply` (before `updateRef`) | `patch-commit-<taskId>-<executionId>-<payloadSha256>` | `CANDIDATE:<commitSha>` (`PREFIX_CANDIDATE`) | Commit object created; branch ref update NOT yet confirmed. | **`OUTCOME_UNKNOWN`** — MUST reconcile against branch head before treating as committed (`PIR-009`). |
| 2 | `PatchApplicationService.apply` (after verification or reconciliation) | `patch-commit-<taskId>-<executionId>-<payloadSha256>` | `COMMITTED:<commitSha>` (`PREFIX_COMMITTED`, no space after `:`) | Ref update verified (head, parent, tree, file bytes). | **`SUCCEEDED`** (extract `commitSha` after `COMMITTED:`). |
| 3 | `BuildBranchCoordinator.createTask` (`P1.2`) | `create-task-<taskId>` | `COMMITTED: created branch <branch> from <headSha> for <taskId>` (space after `:`) | Branch created, files read back, and `task.txt` saved. | **`SUCCEEDED`** (matches `COMMITTED:` prefix). |
| 4 | `ContractProvisioner.createBranch` (new branch) | `provision-<taskId>-branch` | `the branch was created from <baseSha>` | Task branch created from `baseSha`. | **`SUCCEEDED`** (known provisioner success entry). |
| 5 | `ContractProvisioner.createBranch` (existing branch adopted, `P1.3`) | `provision-<taskId>-branch` | `the branch was adopted at <existingHead> from <baseSha>` | Existing branch verified back to `baseSha` and adopted. | **`SUCCEEDED`** (known provisioner success entry). |
| 6 | `ContractProvisioner.writeFile` (`P1.3`) | `provision-<taskId>-write-<path_with_/_as__>` | `the file was written at commit <resultingHeadSha>` (`WRITE_COMMIT_PREFIX`) | File written and resulting commit SHA recorded. | **`SUCCEEDED`** (known provisioner success entry; preserves commit SHA for lineage check). |
| 7 | `ContractProvisioner.writeFile` (legacy / null head fallback) | `provision-<taskId>-write-<path_with_/_as__>` | `the file was written` (`WRITE_DETAIL_FALLBACK`) | Legacy file write without commit SHA. | **`SUCCEEDED`** (known legacy provisioner success entry). |
| 8 | `GitDataCommitter.commit` (via `TaskSetupViewModel.commitDelivery`, `DossierProvisioner`, `ResponseIntake`, `GitHubTransferCommitter`, `GitHubDeliveryBranchCommitter`) | `commit-<taskId>-<deliveryDigest>` / `dossier-<contractSha>` / `response-<responseId>-<contractSha>` / `transfer-<taskId>-<responseId>-<headSha>` / `delivery-<taskId>-<targetHeadSha>-<responseIds>` | `the delivery was committed as <commitSha>` (`GitDataCommitter.DETAIL_PREFIX`) | Ref updated non-force and every file verified by read-back. | **`SUCCEEDED`** (known committer success entry; carries commit SHA). |
| 9 | `ResponseBranchProvisioner.issue` | `issue-response-<taskId>-<responseId>-branch` | `the response branch <permittedBranch> was created from <issueBaseSha>` | Response branch created from verified `issueBaseSha`. | **`SUCCEEDED`** (known v3.1 provisioner success entry). |
| 10 | `recordFailure` (P2.4; no production caller yet) | any | `FAILED: <detail>` | The operation failed. | **`FAILED`** |
| 11 | `markUncertainOnRestart` (P2.4; no production caller yet) | any | `OUTCOME_UNKNOWN: ...`, then `disposition=` and `taskId=` lines | Restart found no outcome. | **`OUTCOME_UNKNOWN`** (reconcile) |
| 12 | Any unrecognised / empty / corrupt `.done` file | any `*.done` | Anything not matching rows 1–11 above | Unknown or corrupted entry. | **Flagged** (`MIG-4` / `ADD-002`); never imported as `SUCCEEDED`. |

> **Implementation note for `P2.4` / `P2.6`:** Notice the minor formatting difference between row 2 (`PatchApplicationService`: `"COMMITTED:" + sha`, no space) and row 3 (`BuildBranchCoordinator`: `"COMMITTED: created branch ..."`, with space). Migration classification MUST check `detail.startsWith("COMMITTED:")` and trim when extracting payloads, and MUST check `detail.startsWith("CANDIDATE:")` before any general rule so no candidate-only file is misclassified.

---

## 5. Cross-Store Linkages & Migration Invariants (`P2.6`)

**Target constraints from P2.2 and P2.4:**
- Every child table references `tasks`, so the task row is written before its attempts, artifacts, operations or events. This also applies to projection (`P2.5`).
- `operation_id` is unique in `task_operations`, so a repeated import updates the row (`MIG-3`).
- The database is at version 1 with its schema exported to `bbranch/schemas/`. A schema change needs a new version and a migration; there is no destructive fallback.

1. **Identity linking across stores:**
   - PoC flow: `task/task.txt` (`taskId`) ↔ `artifacts/<taskId>/*.record` ↔ `<taskId>/<fileName>`.
   - Guided setup flow: `drafts/<draftId>.json` (`id`, `published_digest`) ↔ `contracts/<taskId>.json` (`task_id == draftId`, `digest == published_digest`) ↔ `operations/provision-<taskId>-*` & `operations/commit-<taskId>-*` & `operations/patch-commit-<taskId>-*` ↔ `archive/<taskId>/manifest.json` (`files/...`).
   - v3.1 flow: `v31/trusted-records.jsonl` (`payload.task_id`) ↔ `operations/dossier-<contractSha>`, `operations/issue-response-<taskId>-*`, `operations/response-<responseId>-*`, `operations/transfer-<taskId>-*`, `operations/delivery-<taskId>-*`. (`v31/operators.json` is global device operator authorization.)
2. **Co-existence & non-destruction (`MIG-1`, `MIG-5`):** Migration (`P2.6`) reads the paths above read-only, verifies SHA-256 digests without re-serialising contracts (`CON-1`, `CON-2`), preserves unreadable/corrupt sources while importing valid siblings (`MIG-4`), and records a completion marker so repeated runs are idempotent (`MIG-3`).
3. **Exit check confirmation (`P0.5`):** Every persistent file store, transient `SavedStateHandle`/in-memory state store, and journal entry writer in `:bbranch` is accounted for above against the codebase.
