# Contract mapping design (P0.4)

**Status:** In force when the pull request that adds it (#106) is merged; merging records the owner's approval  
**Specification:** v2 §6.3, CON-1 to CON-8  
**Addenda in force:** ADD-002, ADD-004, ADD-005  
**Decision:** D-02 = A (one `TaskContract` subtype)  
**Schema:** [`btc-1.3.schema.json`](btc-1.3.schema.json)

## 1. Model

| Item | Value |
|---|---|
| Framework type | `BuildBranchContract : TaskContract`, in `bb:contract/` |
| `typeId` / `typeVersion` | `gitana.buildbranch` / `1` |
| Preferred wire form | BTC 1.3 (`contract.name = "build-task"`, `contract.version = "1.3"`) |
| Profile | `contract.profile`: `single_branch` or `dossier` |
| Module dependency | `:bbranch` gains `:task:contract` only (MOD-3) |

The BTC document is authoritative. `TaskCore` is a read-only projection of it (§4), and the whole document is kept in
the extension fields (§5), so the mapping drops nothing.

## 2. BTC 1.3 document

The schema is normative. It is derived from BTC 1.2, keeps `additionalProperties: false` on every object, and uses only
keywords that `CompiledSchema` implements. P2.1 copies it into the module resources.

| Block or field | `single_branch` | `dossier` |
|---|---|---|
| `contract.name`, `version`, `profile`, `created_by`, `created_at` | required | required |
| `contract.supersedes_task_id`, `supersedes_contract_sha` | forbidden | optional |
| `task.task_id`, `title`, `objective`, `success_criteria` | required | required |
| `task.description` | optional | required |
| `task.execution_id`, `attempt` | optional | optional |
| `repository.provider`, `repository`, `branch`, `base_sha`, `template_revision` | required | required |
| `repository.repository_id` | optional | required |
| `repository.target_branch` | optional | optional |
| `repository.branch` form | `bbranch/task-…` (BR-1) | `task/task-…` |
| `inputs[]` | optional; any repository path; `digest` optional | optional; dossier context path; `digest` required |
| `policy.approved_write_paths`, `denied_paths`, `protected_actions` | required | required |
| `policy.denied_paths` must contain | `.git/`, `.github/workflows/`, `.bbranch/` | the same and `.build-branch/` |
| `policy.allow_delete` | optional | optional |
| `execution` | required | required |
| `delivery.mode` | `outputs_only` | `pull_request` |
| `delivery.transport` | `git_push`, `structured_text_v1`, `unified_diff_v1` | `unified_diff_v1` only |
| `delivery.required_artifacts` (at least one with `required: true`) | required | required |
| `delivery.limits` | `max_total_bytes` | all three limits |
| `delivery.reports_schema` | forbidden | required (`exit-report/v1`) |
| `delivery.deliverables_schema` | forbidden | optional |
| `delivery.archive_before_cleanup` | `true` | `true` |
| `dependencies`, `budgets`, `dossier`, `context`, `acceptance` | forbidden | required |

`base_sha` replaces the 1.1 name `base_revision`.

**Cross-field rules** beyond the schema: the branch ends in `task_id`; artefact paths are safe, unique, inside the
approved paths and outside the denied paths. A `dossier` contract must also pass every rule of the Phase 0
specification §5.2, as `Btc12Validator` does today. A rule that cannot be decided refuses the contract.

## 3. Canonical form, digest and storage

1. Canonical bytes follow the Phase 0 specification §4.2 (`Json.write`): UTF-8, sorted keys, no insignificant
   whitespace.
2. Absent optional fields are **omitted**. No `""`, `0` or `null` placeholders (the 1.2 rule, not the 1.1 one).
3. YAML may be used for authoring, with the safe profile of §4.1. Only canonical JSON is hashed.
4. `contract_sha` is the lowercase hex SHA-256 of the canonical bytes.
5. At freeze, the bytes are stored **verbatim** in the revision record beside the digest (today
   `PublishedContractStore.contractJson`; `ContractRevision` after P2.2). They are never re-serialised to recompute it.
6. Loading verifies that the stored bytes hash to the digest and parse to the same document. A mismatch fails closed.
7. CON-7 and CON-8 apply unchanged: a change after freeze is a new revision (a new task with lineage for `dossier`),
   and each attempt records the revision and digest it was issued under.

## 4. `TaskCore` projection

| `TaskCore` field | Source and rule |
|---|---|
| `taskId` | `task.task_id` |
| `boundary` | `Repository(repository.repository_id)`, or `repository.repository` when there is no id |
| `createdBy` | `contract.created_by` |
| `createdAtMillis` | `contract.created_at`, truncated to milliseconds (the document keeps full precision) |
| `updatedAtMillis`, `revision` | From the revision record; `revision` starts at 1 |
| `title`, `objective`, `description` | The `task` fields; `description` is empty when absent |
| `deliverables` | One per artefact with `required: true`. `id`: the path, or `artifact-` + the first 16 hex of SHA-256(path) when the path is not a valid identifier. `description`: the artefact description, or the path when blank. `artifactType`: `media_type`, or `file`. `destination`: the path |
| `acceptance` | `criterion-<n>` for `task.success_criteria[n]` (from 1): mandatory, `HumanReview("operator")`. For each checkable invariant, `invariant:<id>`: mandatory, `Automated("<id>@<version>")`, description is its path |
| `authority.allowedOperations` | `repository.read`, plus `repository.write_approved_paths` (`single_branch`) or `repository.write_response_branch` (`dossier`); plus `repository.delete_approved_paths` when `allow_delete` is true |
| `authority.forbiddenOperations` | `policy.protected_actions` |
| `authority.networkAllowed`, `approvalRequired` | `false`, empty |
| `constraints.resourceLimits` | `max_duration_seconds`, `max_attempts`, `max_total_bytes`, and the patch limits when present |
| `inputs` | `TaskInput(id, path, "")`. Digest, media type and trust stay in the document |
| `originReference` | `contract.supersedes_task_id`, if present |
| `parentTaskId`, `scope`, `outOfScope`, `workerRequirements`, `disciplineProfile` | Not set |
| `contractVersion` | `TaskContractVersion.CURRENT` |

`authority` describes the contract; it grants and enforces nothing by itself.

## 5. Extension fields

| Key | Content |
|---|---|
| `document` | The whole BTC document as `TaskValue` (objects, arrays, strings, integers and booleans map one to one) |
| `canonical_digest` | `contract_sha`; absent on a draft |

`onValidate()` runs the schema and cross-field rules for the document's version and checks that `TaskCore` equals the
projection of §4. The factory preserves both keys, as `TaskContractRegistry.restore` requires. No value may hold a
secret.

## 6. Existing 1.1 and 1.2 contracts

Their bytes and digests are kept verbatim. Nothing converts them to 1.3, so no published digest changes (CON-2, CON-3,
AC-10 stand).

| Version | Until P2.7 | After P2.7 |
|---|---|---|
| 1.1 | Live format of the original flow and guided setup, checked by `ContractValidator` | Read-only. It has no `created_by` or `created_at`, so it cannot satisfy `TaskContract.validate()`; it is flagged, and nothing is invented (CON-5) |
| 1.2 | Live format of the dossier flow, checked by `Btc12Validator` | Read-only |

Continuing a legacy task needs an operator-confirmed new revision in 1.3 (CON-5).

**Known published contracts.** The owner states that Build Branch has not been operated end to end on a device. The
repository does hold app-format 1.1 contracts on `bbranch/task-vkebu3o8rv` (6 December 2026) and
`bbranch/task-dy0uhxn561` (10 December 2026). Whether these were test runs is not recorded. The rules above keep them
intact either way. Use them as 1.1 legacy fixtures.

## 7. Delivery in two packages

**P2.1 (additive; no producer or consumer changes):**

1. Add the `:task:contract` dependency, `BuildBranchContract`, its factory and registry registration.
2. Add the 1.3 schema, codec, cross-field validator and the projection of §4.
3. Wrap 1.1 and 1.2 documents in `BuildBranchContract` without changing their bytes.
4. Tests: 1.3 byte and digest round-trip for both profiles; registry restore; every projection rule; 1.1 flagged
   read-only; 1.2 digest unchanged; invalid contracts refused.

**P2.7 (move to 1.3; needs its own authorisation):**

1. Original flow and guided setup (`AgentPromptBuilder`, `TaskSetupContractBuilder`, `ContractProvisioner`,
   `ContractValidator`) write and read 1.3.
2. Dossier flow (`DossierBuilder`, `FreezeGate`, `ResponseGate`, `DeliveryGate`, `DeliveryManager`, `V31Schemas`) reads
   1.3 through `BuildBranchContract`.
3. A writer supplies `created_by` as the authenticated operator subject (`github:<id>:<login>`). If none is available,
   freeze is refused.
4. `BuildTaskContract` and `Btc12Contract` stop being public contract models; only legacy readers remain.
5. Existing flow tests pass on 1.3; a frozen 1.1 or 1.2 task still opens read-only.

## 8. Exit check (P0.4)

- [x] Schema for both profiles. It was checked outside the app with the Python `jsonschema` library: the v3.1 test
  fixture and both branch contracts, converted to 1.3, validate. It has not been run through `CompiledSchema`.
- [x] Projection, extension fields, digest, storage and legacy rules.
- [x] Migration of the dossier flow assigned (P2.7).
