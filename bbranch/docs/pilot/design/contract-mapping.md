# Contract mapping design (P0.4)

**Status:** Approved with this pull request (owner direction 2026-12-13)  
**Specification:** unified-build-branch-pilot-architecture-specification-v2.md §6.3, CON-1…CON-8  
**Addenda in force:** ADD-002, ADD-004, **ADD-005** (this design); ADD-001 superseded by ADD-005  
**Decision:** D-02 = A (one `TaskContract` subtype; canonical bytes preserved from freeze forward)  
**Unblocks:** P2.1

---

## 1. Purpose

Define how Build Branch becomes a single framework contract type so that P2.1 can implement mapping, factory registration, and tests without inventing field rules or digest policy.

Owner facts used by this design:

- Build Branch has **not** been operated end-to-end on device. There are **no** production published digests for BTC 1.1 or BTC 1.2 that must be preserved byte-for-byte on existing installs.
- `Btc12Contract` was introduced as a parallel class rather than an evolution of `BuildTaskContract`.
- Therefore the pilot adopts **one implementation class**, **one `TaskContract` subtype**, and **one new preferred codec: BTC v1.3**.

---

## 2. Target model

| Item | Value |
|------|--------|
| Framework type | Subtype of `TaskContract` (`:task:contract`) |
| `typeId` | `gitana.buildbranch` |
| `typeVersion` | `1` (initial) |
| Preferred wire codec | **BTC v1.3** (`contract.name = "build-task"`, `contract.version = "1.3"`) |
| Kotlin implementation | One class (working name `BuildBranchContract` / package under `bb:contract/`). Replaces dual first-class status of `BuildTaskContract` and `Btc12Contract`. |
| Module dependency | `:bbranch` depends on `:task:contract` only (MOD-3). |

Both delivery profiles (`single_branch` and `dossier`) are expressed **inside** BTC v1.3 via a profile field and profile-specific blocks, not as separate contract types (D-06 = A).

---

## 3. Digest and freeze rules

From **freeze of a BTC v1.3 revision onward**, CON-2 and CON-3 apply strictly:

1. Canonical bytes are the exact UTF-8 serialisation produced by the BTC v1.3 codec (deterministic key order as defined by the codec).
2. Digest = SHA-256 of those bytes, lowercase hex.
3. Frozen / published bytes are stored **verbatim**. They are never re-serialised to “recompute” a digest.
4. Each execution attempt records the exact revision id and digest it was issued under (CON-8).
5. Draft → freeze → change-after-freeze follows CON-7 (new revision; dossier profile may create a new task with lineage).

**Legacy 1.1 / 1.2 source in the repo:** treated as **import sources only**. P2.1 maps them into `gitana.buildbranch` + BTC v1.3 for any remaining in-tree fixtures or drafts. There is no requirement to emit byte-identical 1.1 or 1.2 documents after cut-over. If a 1.1/1.2 document cannot satisfy `TaskContract.validate()`, import it read-only and flagged (CON-5); do not invent missing fields.

---

## 4. Field map

### 4.1 `TaskCore` (shared)

| TaskCore field | BTC v1.3 source | Notes |
|----------------|-----------------|-------|
| `taskId` | `task.task_id` | Immutable identity (PR-1). |
| `boundary` | `repository` → `TaskBoundary.Repository(repository_id or owner/name)` | Prefer stable `repository_id` when present; else slug. |
| `createdBy` | `contract.created_by` | Operator principal id. |
| `createdAtMillis` | `contract.created_at` | Parse ISO-8601 / epoch as codec defines. |
| `title` | `task.title` | |
| `objective` | `task.objective` | |
| `description` | `task.description` | |
| `deliverables` | Profile-dependent: `delivery.required_artifacts` and/or dossier category files | Map path, media type, description; artifact type from profile. |
| `acceptance` | `task.success_criteria` + `acceptance.*` | Human-review criteria and automated invariants both representable. |
| `authority` | Derived from `policy` (allowed/denied paths, protected actions) | Operations sets from known write/path actions; fail closed. |
| `revision` | Contract revision counter at freeze | Increases on material change after freeze. |
| `updatedAtMillis` | Last freeze / update timestamp | |
| `scope` / `outOfScope` | Optional lists if present in v1.3 | |
| `inputs` | `inputs[]` | id, reference/path, description; no secrets. |
| `constraints` | `execution` limits, delivery limits, budgets | resourceLimits + policyReferences as needed. |
| `workerRequirements` | Optional capabilities/environment | Empty if not declared. |
| `parentTaskId` / `originReference` | Lineage / import provenance when present | Dossier supersedes fields map here or to relationships. |
| `disciplineProfile` | Optional | |
| `contractVersion` | Framework `TaskContractVersion.CURRENT` | Independent of BTC wire version. |

### 4.2 Extension fields (`gitana.buildbranch`)

All BTC-specific data that is not a natural `TaskCore` field lives in `extensionFields()` as portable `TaskValue`s. Required keys for typeVersion 1:

| Extension key | Content |
|---------------|---------|
| `btc_version` | `"1.3"` |
| `profile` | `"single_branch"` \| `"dossier"` |
| `repository` | provider, repository slug, repository_id, branch, base_sha / base_revision, template_revision |
| `policy` | approved_write_paths, denied_paths, protected_actions |
| `delivery` | mode, transport (allowed/preferred/fallback), required_artifacts, limits, archive_before_cleanup |
| `execution` | max_duration_seconds, max_attempts (and dossier budgets when profile = dossier) |
| `dossier` | categories + file refs (path, sha256, size_bytes); only when profile = dossier |
| `acceptance_extra` | checkable_invariants, structured acceptance beyond TaskCore criteria |
| `lineage` | supersedes_task_id, supersedes_contract_sha when present |
| `canonical_digest` | SHA-256 of frozen BTC v1.3 bytes (when frozen) |
| `execution_id` / `attempt` | Present when the wire form still carries attempt-scoped ids (map carefully: task identity stays `taskId`) |

Factory restore must preserve `typeId`, `typeVersion`, `core`, and `extensionFields` exactly (`TaskContractRegistry` already enforces this).

### 4.3 Features taken from each legacy form

**From BTC 1.1 (`BuildTaskContract`)**  
Typed blocks (task, repository, policy, delivery, execution, inputs); explicit transports; deliverable list; path policy and limits; unit-testable data class shape.

**From BTC 1.2 (`Btc12Contract`)**  
Schema discipline; dossier categories and file refs; acceptance / checkable invariants; budgets and richer constraints; supersedes lineage fields.

**BTC v1.3** merges these into one document. Profile selects which blocks are required.

---

## 5. Validation

1. **New / frozen tasks:** must pass `TaskContract.validate()` **and** BTC v1.3 structural validation before freeze (CON-4).
2. **Legacy 1.1 / 1.2 import:** if mapping cannot satisfy `TaskContract.validate()`, import read-only and flagged; missing fields not invented (CON-5). Continuing requires operator-confirmed new revision in v1.3.
3. Subtype rules via `onValidate()`: profile-required blocks present; digest present when frozen; no blank extension keys; no secrets in extension values.

---

## 6. Factory and module wiring (P2.1 scope)

1. Add `:bbranch` → `:task:contract` dependency (`bbranch/build.gradle.kts`).
2. Implement `BuildBranchTaskContract` (name as implemented) extending `TaskContract` with `typeId = "gitana.buildbranch"`.
3. Register factory on `TaskContractRegistry` at graph/DI startup.
4. BTC v1.3 encode/decode + digest helpers under `bb:contract/`.
5. Import adapters from legacy 1.1 / 1.2 types **for tests and any remaining in-tree sources**; do not keep two permanent public models.
6. Tests (P2.1 exit):
   - Byte and digest round-trip on BTC v1.3 fixtures.
   - Restore via registry preserves fields.
   - Legacy 1.1 / 1.2 fixtures map or fail closed per CON-5.
   - Validation failures of incomplete contracts.

---

## 7. What this design deliberately does not do

- Does not implement Room, journal, or migration (later Phase 2 packages).
- Does not rewrite the specification file in place (addenda govern).
- Does not require live GitHub or device runs for P0.4 / P2.1.
- Does not claim byte-identity with historical 1.1 / 1.2 published digests (none exist on device per owner).

---

## 8. Exit check (P0.4)

- [x] Field map TaskCore ↔ BTC v1.3 documented.
- [x] Extension field set documented.
- [x] Digest / freeze rules documented.
- [x] Legacy import policy documented.
- [x] Factory and P2.1 implementation notes documented.
- [x] Owner typeId and codec names fixed: `gitana.buildbranch`, BTC v1.3.
- [x] ADD-005 records the supersession of dual permanent BTC classes.

Owner approval of this document is recorded by merging the pull request that adds it and updates the registers.
