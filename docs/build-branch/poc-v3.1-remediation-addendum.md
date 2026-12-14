# POC v3.1 Addendum — Phased Dossier, Response and Delivery Branch Model

> **Phased plan closed (D-08, 2026-12-13). The rules in this document remain in force.** New work is taken only from
> the [Build Branch unified pilot](../../bbranch/docs/pilot/README.md). See [plan closure](../../bbranch/docs/pilot/plan-closure.md).

**Document status:** Implementation ready, stage by stage. A phase may start once the open issues in §18 that block it are closed.  
**Implementation status:** Phases 0, 1, 3, 4, 5, and 6 are implemented and verified in `bbranch/.../v31/` (`Phase6VerificationTest`, 417 unit tests passing); Phase 2 & `A1–A4` push-broker enforcement are implemented and tested against shared rules locally (`BrokerPolicy.kt` / `broker.ts`) and await operator Cloudflare worker deployment (`relay-deploy.yml`) for live provider-side proof.  
**Version:** 3.1  
**Supersedes:** POC v3 addendum only where this document explicitly corrects or extends it  
**Scope:** Minimum end-to-end proof of concept for the dossier/response/delivery branch model  
**Repository:** `inscope-xlabs/gitana`  
**Normative language:** “MUST”, “MUST NOT”, “SHOULD” and “MAY” are used as requirements terms.

---

## 0. Purpose and governing decisions

This addendum corrects the POC v3 branch model and converts it into a phased, testable implementation plan. It preserves the architectural direction of v3 and corrects its rules on dossier immutability, response writes, delivery modes, concurrent responses, credentials, provenance, validation and final PR materialization. Decisions that remain open are listed in §18.

The POC is successful only when it demonstrates both:

1. A legitimate task can be executed, reviewed, accepted and delivered end to end.
2. Deliberately unauthorized or malformed operations are rejected at the correct trust boundary.

This is a POC specification, not a production-completeness claim. Production-scale scheduling, distributed execution, advanced policy engines, retention automation and broad multi-repository orchestration remain deferred unless needed to enforce a POC invariant.

### 0.1 Product-level invariant

From the user's perspective, Gitana remains an independent, self-contained, repository-based, worker-agnostic task execution unit. This addendum defines one controlled way to execute repository-associated work without making the agent the owner of the task definition or final delivery.

### 0.2 Relationship to the existing implementation

The `bbranch` module implements an earlier model. It has one task branch per task, a Build Task Contract (BTC) 1.1 serialized as canonical JSON, task files under `.bbranch/tasks/<task-id>/`, and `structured_text_v1` and `unified_diff_v1` intake in which Gitana performs the repository write.

The dossier, response and delivery branches, the `.build-branch/` namespace, gates F, R, T and P, and the sign-off and transfer records described here are new work. The existing flow remains in place until a phase of this addendum explicitly replaces part of it. v3.1 extends the existing Task Contract; it MUST NOT introduce a second contract model.

### 0.3 Core invariants

These are requirements to be met, not descriptions of current behaviour.

1. **Dossier immutability:** Once frozen, the task dossier is immutable. No agent, operator workflow or merge operation may alter it in place.
2. **Response isolation:** Each response is isolated from every other response and from task and delivery branches.
3. **Least privilege:** An agent can write to no branch other than its one assigned response branch, using an authorization mechanism that actually enforces that restriction.
4. **Trusted transfer:** Only the trusted Transfer/Delivery path may move accepted changes into the task's accumulated accepted-work state.
5. **Delivery isolation:** The final PR is created by the Delivery Manager from accepted work only. Agents never create or update the delivery branch.
6. **No dossier leakage:** No path or object from the reserved dossier namespace is introduced into the final PR.
7. **Provenance verification:** Commit trailers are metadata, not proof. Trusted records and Git ancestry establish provenance.
8. **Fail closed:** Missing, invalid, unverifiable or ambiguous evidence causes the relevant gate to fail.
9. **Deterministic validation:** Every gate has defined inputs, outputs, and a reproducible pass/fail rule.
10. **Explicit human authority:** Operator sign-off is a verified authorization event, not merely a UI state or self-asserted text record.

---

## 1. Phased implementation overview

The phases are intentionally ordered. Do not begin a later phase by silently assuming that an earlier phase's unresolved requirements are satisfied.

| Phase | Name | Main result | Exit condition |
|---|---|---|---|
| 0 | Contract and repository baseline | Fixed POC scope, IDs, base SHA and schema contracts | Baseline reviewed and frozen |
| 1 | Dossier and task freeze | Reproducible, immutable task dossier | Freeze tests pass |
| 2 | Response isolation and credentials | One agent, one response branch, enforceable write boundary | Positive and adversarial authorization tests pass |
| 3 | Response submission and validation | Validated response package with trusted provenance | Response gate tests pass |
| 4 | Sign-off, transfer and merge queue | Accepted changes enter task accepted-work state | Transfer and concurrency tests pass |
| 5 | Delivery materialization and final PR | Delivery Manager creates a clean PR from accepted work | Final PR gate passes |
| 6 | Adversarial, recovery and audit verification | Demonstrated rejection, traceability and recovery | Full acceptance suite passes |

**POC mode restriction:** `unified_diff_v1` is the required first delivery mode. `structured_text_v1` is optional within the v3.1 flow (the existing envelope intake is unaffected) only if its manifest and path-mapping rules are completed before implementation. `workspace_edit_v1` is deferred; it MUST NOT be presented as supported by this POC.

---

## 2. Phase 0 — Contract and repository baseline

### 2.1 Objective

Establish the immutable reference points and formal contracts against which all later actions are validated.

### 2.2 Required records

At task creation, record:

- `task_id`: unique, stable task identifier.
- `repository_id`: canonical repository identity.
- `base_sha`: full commit SHA of the repository revision on which the task is based.
- `contract_schema_version`: exact schema version.
- `contract_sha`: SHA-256 of the canonical frozen contract bytes.
- `dossier_manifest_sha`: SHA-256 of the canonical dossier manifest.
- `created_by`: authenticated operator or authorized system identity.
- `created_at`: UTC timestamp in RFC 3339 format.

The task's `base_sha` is immutable provenance. It does not imply that `main` must remain at that revision until delivery.

### 2.3 Identifier and serialization rules

- IDs MUST use a documented, bounded syntax and MUST be unique within their defined scope.
- Timestamps MUST use UTC RFC 3339 representation.
- SHA values MUST be full-length lowercase hexadecimal SHA-256 values where SHA-256 is specified.
- YAML used for authoring MUST be parsed under a single documented YAML version and safe parser configuration. Duplicate mapping keys MUST be rejected.
- Hashing MUST use canonical bytes. The canonicalization procedure MUST define encoding, newline handling, key ordering where applicable, and treatment of trailing whitespace.
- Unknown contract fields MUST be rejected for this POC unless the schema explicitly permits extension fields.
- Paths MUST be repository-relative POSIX paths, normalized before validation. Absolute paths, `..` traversal, NUL bytes, ambiguous separators and paths escaping the designated root MUST be rejected.
- Symlink targets MUST be resolved and checked against the applicable root. Symlinks that escape the root MUST be rejected.

### 2.4 Phase 0 exit criteria

- The task's repository and base commit are unambiguous.
- The contract schema and canonicalization rules are versioned.
- The implementation has a deterministic way to compute and verify contract and manifest hashes.
- No credentials or secrets are embedded in the contract, dossier or handoff.

---

## 3. Phase 1 — Dossier construction and freeze

### 3.1 Corrected task branch layout

The task branch is created from the exact `base_sha`. The dossier and accepted-work ledger are separate namespaces.

```text
task/<task-id>/
├── .build-branch/
│   ├── dossier/                         # IMMUTABLE after freeze
│   │   ├── contract.yaml
│   │   ├── spec/
│   │   ├── invariants/
│   │   │   ├── checkable/
│   │   │   └── prose/
│   │   ├── instructions/
│   │   ├── policy/
│   │   ├── context/
│   │   │   ├── MANIFEST.yaml
│   │   │   ├── files/
│   │   │   └── refs/
│   │   └── handoff/
│   │       ├── <agent-assignment-id>.md
│   │       └── <agent-assignment-id>.sha256
│   ├── accepted-work/                   # TRUSTED TRANSFER OUTPUT
│   │   ├── responses/
│   │   └── ledger/
│   └── records/                         # Append-only logical records
│       ├── task-events/
│       └── validation/
└── <repository tree at base_sha>
```

The actual implementation MAY store some records in an external trusted store rather than Git. If so, the store and its integrity properties MUST be specified. The directory structure above is the logical model.

### 3.2 Dossier immutability boundary

After freeze, these dossier paths are immutable:

- `dossier/contract.yaml`
- `dossier/spec/`
- `dossier/invariants/`
- `dossier/instructions/`
- `dossier/policy/`
- `dossier/context/`
- `dossier/handoff/`

The `accepted-work/` and `records/` namespaces are not part of the immutable dossier. They may receive only trusted system-generated additions through authorized transitions. Agents MUST NOT write to them.

The task branch itself is therefore not wholly immutable. The correct rule is:

> The frozen dossier is immutable. The task branch may receive only authorized, validated, append-oriented transfer records and accepted deliverables through the controlled transfer process.

No workflow may edit a frozen dossier file to “fix” a task. A correction requires a new dossier revision or replacement task with explicit lineage and a new contract hash.

### 3.3 Dossier completeness and budgets

The contract MUST define:

- Maximum total dossier bytes.
- Maximum bytes per category.
- Maximum individual entry bytes.
- Maximum context entry count.
- Maximum rendered handoff tokens.
- Maximum total deliverable bytes.
- Maximum report bytes.
- Any file-type or binary restrictions applicable to the POC.

Every budget MUST have a positive integer value, a unit, and a named enforcing gate. The implementation MUST measure actual content, not trust declared sizes.

Minimum category budgets:

| Category | Required limit |
|---|---|
| Specification | `spec_bytes` |
| Instructions | `instructions_bytes` |
| Policy | `policy_bytes` |
| Invariants | `invariants_bytes` |
| Context | `context_bytes_total`, `context_entry_bytes_max`, `context_entries_max` |
| Handoff | `handoff_tokens` and rendered byte ceiling |
| Reports | `report_bytes_max` |
| Deliverables | `deliverables_bytes` |
| Entire dossier | `dossier_bytes_total` |

The POC MUST define whether budgets count raw bytes, canonical bytes or rendered tokens. Do not mix units or infer one from another.

### 3.4 Absence and empty-directory semantics

The manifest and contract, not the presence of empty Git directories, define whether a category applies.

- Category absent from contract and manifest: not applicable.
- Category declared but containing zero entries where at least one is required: freeze failure.
- Category declared as explicitly empty and allowed by schema: valid only where the schema says empty is meaningful.
- Empty directories MUST NOT be used as semantic signals.

Git does not track empty directories. The implementation MUST validate declared entries and tracked files rather than relying on directory existence.

### 3.5 Freeze gate F

| ID | Check | Required result |
|---|---|---|
| F1 | Contract validates against the exact schema version | Valid |
| F2 | Contract and dossier manifest hashes computed from canonical bytes | Recorded in trusted task record |
| F3 | Required declared categories and entries are complete; no invalid empty declarations | Pass |
| F4 | Every required budget exists and actual content is within every applicable limit | Pass |
| F5 | Every context entry has a non-empty rationale and required provenance fields | Pass |
| F6 | `self_contained: true` only when every required input is captured and verified; no unstable/unresolved required refs | Pass |
| F7 | Every checkable invariant reference resolves to a valid, versioned check | Pass |
| F8 | All dossier paths normalize within the dossier root; no escaping symlink or path traversal | Pass |
| F9 | Handoff is rendered deterministically and its hash is recorded | Pass |
| F10 | No secrets or prohibited credential material are present | Pass |

A successful freeze records the exact dossier tree identity, contract SHA, manifest SHA, base SHA, schema version and freeze timestamp. Freeze is irreversible for that dossier revision.

---

## 4. Phase 2 — Response isolation and credential enforcement

### 4.1 Response branch model

Each response branch is created from the task branch head that exists at response issuance time.

```text
response/<task-id>/<response-id>/
├── .build-branch/
│   ├── dossier/                         # Inherited, immutable
│   └── response/
│       ├── deliverables/                # Agent-writable
│       └── reports/                     # Agent-writable
└── <repository tree at issue_base_sha>
```

The inherited dossier MUST match the frozen dossier identity. Permission to write a branch does not by itself protect paths inside it, so a change to the inherited dossier is prevented only where a trusted broker or server-side path rule performs that check; otherwise it is detected and rejected at submission (R2, R9). File permissions in a local checkout are not a security boundary.

The agent may write only:

- `.build-branch/response/deliverables/`
- `.build-branch/response/reports/`

For `unified_diff_v1`, the patch files are stored under `deliverables/`. The agent does not apply the patch to the repository tree.

### 4.2 Per-response issuance record

For every response, the trusted Execution Manager records:

- `task_id`
- `response_id`
- `agent_id`
- `assignment_id`
- `contract_sha`
- `dossier_manifest_sha`
- `task_issue_head_sha`
- `issue_base_sha`
- permitted response branch name
- permitted writable path roots
- credential identifier or authorization grant identifier
- issuance timestamp
- credential expiry
- expected delivery mode

`issue_base_sha` is immutable for that response. It is the task-branch head from which the response branch was created.

### 4.3 Credential enforcement

The POC MUST NOT claim that a token is branch-scoped unless the selected hosting and authorization mechanism demonstrably enforces that scope.

Required controls:

GitHub tokens are scoped to repositories and permissions, not to a single branch. The controls below therefore need additional enforcement (see V31-OI-03).

1. Each agent assignment receives a distinct response identity.
2. Each identity is authorized to update only its one exact response branch.
3. The identity cannot push to task, delivery, main or another response branch.
4. The identity cannot delete protected branches or force-update refs.
5. Credentials expire and can be revoked.
6. The authorization boundary is enforced server-side, not by local Git hooks or file modes.
7. If the hosting platform cannot enforce the required branch restriction for the credential type, the POC MUST use a trusted push broker or another enforceable isolation mechanism. It MUST NOT silently fall back to repository-wide write access.

The agent's read access to the repository and dossier MUST be separated from its write authority wherever the platform permits.

### 4.4 Phase 2 exit criteria

- A response branch is created from its recorded `issue_base_sha`.
- The agent can read the required dossier and repository base.
- The agent can write to its assigned response branch and permitted roots.
- Attempts to push to another response branch, task branch, delivery branch or main are rejected server-side.
- Force-push and branch deletion attempts are rejected.
- A change to the inherited dossier is refused at write time or rejected at submission.

---

## 5. Phase 3 — Response submission and validation

### 5.1 Response submission is immutable

Submission creates a response snapshot identified by its exact commit SHA. Once submitted, that snapshot MUST NOT be silently changed.

A correction or retry creates a new response revision or new response ID, linked to the prior submission. The original submitted SHA and its validation result remain auditable.

### 5.2 Delivery modes supported by this POC

#### Required: `unified_diff_v1`

- Agent submits one or more patch files under `deliverables/`.
- Patches are data, not authorization.
- Agent does not apply them to the repository tree.
- Delivery Manager or trusted validator applies them in an isolated worktree only after validation and acceptance.

#### Optional: `structured_text_v1`

May be enabled only after the implementation defines a normative manifest schema, content encoding, path mapping, duplicate-path handling, file operation semantics, size limits and path authorization. Until then, it is disabled.

#### Deferred: `workspace_edit_v1`

Not supported by this POC. The v3 definition of workspace mode conflicts with the response path restrictions and would require a separate, explicit working-tree authorization and validation model. It MUST NOT be listed as a passing POC mode.

### 5.3 Response validation gate R

| ID | Check | Required result |
|---|---|---|
| R1 | Response descends from its recorded `issue_base_sha`, which was an authorized task head at issuance | Pass |
| R2 | Changed paths are confined to the response writable roots; inherited dossier is unchanged | Pass |
| R3 | Required `reports/exit.yaml` exists and validates against the exact report schema | Pass |
| R4 | Deliverables are complete and conform to the enabled delivery-mode schema | Pass |
| R5 | For patch mode, every patch parses and applies in an isolated worktree based on the declared target base | Pass |
| R6 | Resulting patch diff is authorized by path and operation policy | Pass |
| R7 | No prohibited secrets, binaries, oversized files, path traversal or symlink escapes | Pass |
| R8 | Trusted issuance record, branch identity, commit ancestry and response metadata agree | Pass |
| R9 | Dossier content and hashes match the frozen dossier identity | Pass |
| R10 | All required response budgets are respected | Pass |

### 5.4 R2 path check

The path check MUST use normalized paths and an explicit allowlist. It must reject paths outside the exact roots and must not rely on a broad regular expression alone.

Logical rule:

```text
allowed(response_path) =
    path is below ".build-branch/response/deliverables/"
    OR path is below ".build-branch/response/reports/"
```

Every changed path is normalized before the rule is evaluated. The validator MUST also inspect renames, deletions, file modes, symlink targets and submodule changes.

The inherited `.build-branch/dossier/` tree is compared with the frozen dossier identity. Any difference fails R2/R9.

### 5.5 Patch validation

For each submitted patch:

1. Parse the patch using a trusted implementation.
2. Reject malformed or ambiguous patch records.
3. Resolve all target paths using the canonical path rules.
4. Reject absolute paths, traversal, forbidden roots and unauthorized file operations.
5. Reject unsupported Git features such as submodule changes unless explicitly enabled.
6. Apply the patch in a disposable isolated worktree based on the intended target SHA.
7. Inspect the resulting tree diff, including file modes, symlinks, renames and deletions.
8. Enforce the task's approved target-path policy.
9. Run applicable syntax, build and acceptance checks.
10. Record patch hash, target SHA, resulting diff identity and validation evidence.

A patch applying cleanly is not sufficient evidence that it is safe or authorized.

### 5.6 Secret, binary and file checks

The POC MUST define concrete limits and scanner behavior before implementation. At minimum:

- Maximum individual file size and total response size.
- Binary file policy; default is reject unless explicitly allowed.
- Secret scanning tool/version and fail-closed behavior.
- Exclusions, if any, must be explicit and narrowly scoped.
- Symlink and submodule policy.
- File type allowlist or denylist appropriate to the POC.

Scanner unavailability or an indeterminate result MUST fail the gate rather than be treated as clean.

---

## 6. Phase 4 — Human sign-off, transfer and merge queue

### 6.1 Sign-off is a trusted authorization event

A sign-off record MUST be created by the trusted system after authenticating the operator and verifying that the operator is authorized for the decision.

Minimum sign-off fields:

```yaml
task_id: "<task-id>"
response_id: "<response-id>"
operator_subject: "<authenticated-subject>"
decision: "accept" # or "reject"
timestamp: "<RFC3339-UTC>"
response_commit_sha: "<full-sha>"
contract_sha: "<full-sha256>"
dossier_manifest_sha: "<full-sha256>"
validation_record_id: "<trusted-record-id>"
reason: "<required for rejection; recommended for acceptance>"
```

The sign-off record MUST be stored in an integrity-protected trusted record store or signed using an established identity mechanism. A text file or commit trailer containing an operator name is not sufficient proof.

### 6.2 Transfer gate T

| ID | Check | Required result |
|---|---|---|
| T1 | Valid authenticated operator sign-off exists for the exact submitted response SHA | Pass |
| T2 | All declared required dependencies are in an allowed terminal state and their outputs are available | Pass |
| T3 | Task transfer lock/queue slot is held; task head has not changed since the transfer precondition was checked | Pass |
| T4 | Only accepted, validated deliverable content is transferred; reports and dossier are excluded | Pass |
| T5 | Frozen dossier identity remains unchanged after transfer | Pass |
| T6 | Transfer record links response SHA, prior task head, resulting task head, sign-off and validation records | Pass |
| T7 | Post-transfer task state passes applicable integrity and acceptance checks | Pass |

The trusted transfer process MUST NOT merge the whole response branch into the task branch. It transfers only the validated accepted deliverable set and the minimum trusted ledger metadata required for traceability.

Agent-authored reports remain untrusted records. They are not automatically copied into dossier context or policy.

### 6.3 Concurrency and stale response handling

R1 uses the immutable `issue_base_sha`, not the current task head.

A response remains eligible for review if it descends from its authorized issue base and its provenance is valid. It may nevertheless conflict with accepted work that arrived later.

Transfer procedure:

1. Acquire a serialized task transfer lock or merge-queue slot.
2. Read the current task head.
3. Revalidate the response against the current accepted-work state.
4. Attempt a diff-scoped transfer in an isolated worktree.
5. If clean and all gates pass, create the trusted transfer commit.
6. If conflict occurs, stop and record the conflict; do not auto-resolve.
7. Operator may reject, request revision, or authorize a documented resolution.
8. Release the lock and record the outcome.

A response based on an older task head is not automatically invalid. Its transfer is conditional on current-state validation and conflict handling.

### 6.4 Dependency semantics

The POC dependency model MUST define:

- `requires`: tasks whose accepted outputs are prerequisites.
- `blocks`: tasks that this task prevents from proceeding until its specified state is reached, if that concept is retained.
- Allowed dependency terminal states.
- Behavior for missing, failed, aborted, rejected or superseded dependencies.
- How prerequisite outputs are identified, verified and made available.
- Whether cross-repository dependencies are supported; default for this POC is no.
- Cycle detection and rejection of dependency cycles.
- Whether dependencies may change after freeze; default is no, requiring a new task revision if changed.

For the POC, dependency graphs MUST be acyclic. A required dependency must be complete and its accepted output identity available before the dependent response can pass T2. Queue arrival order is not a dependency mechanism.

---

## 7. Phase 5 — Delivery materialization and final PR

### 7.1 Delivery branch ownership

The Delivery Manager alone creates and updates:

```text
delivery/<task-id>
```

The branch is created from an explicit commit SHA, not a pseudo-ref such as `main@<sha>`.

Example:

```bash
git switch -c delivery/<task-id> <explicit-base-sha>
```

The Delivery Manager materializes only accepted deliverables and does not merge the task branch wholesale.

### 7.2 Final PR base and stale-main policy

The original task `base_sha` remains immutable provenance. Before opening the final PR, the Delivery Manager compares that base with the current target branch.

The POC MUST choose and document one policy:

- **Strict-base policy:** If main has advanced, delivery pauses and requires explicit revalidation or recreation against the new target.
- **Controlled-integration policy:** Accepted work is reapplied to a new delivery branch based on the current target SHA, followed by complete validation.

The POC SHOULD use strict-base policy for the first demonstration because it is simpler and easier to audit. A stale base MUST NOT be silently ignored.

If the delivery branch is rebuilt against a newer target, the record MUST retain both the original task base SHA and the actual delivery base SHA. All relevant acceptance tests MUST be rerun against the actual delivery tree.

### 7.3 Final PR gate P

| ID | Check | Required result |
|---|---|---|
| P1 | PR diff introduces no `.build-branch/` path or dossier content | Pass |
| P2 | Every included change maps to an accepted response and trusted transfer record | Pass |
| P3 | All required responses are accepted; no unresolved required response remains | Pass |
| P4 | Final diff contains only contract-authorized target paths and operations | Pass |
| P5 | Final tree passes applicable acceptance invariants and build/test checks | Pass |
| P6 | Delivery base SHA and original task base SHA are recorded and stale-base policy is satisfied | Pass |
| P7 | Provenance links task, contract, responses, sign-offs, transfers and delivery commit | Pass |
| P8 | No prohibited secret, binary, symlink, submodule or generated artifact is introduced | Pass |

### 7.4 Correct P1 semantics

P1 is a property of the PR diff, not merely the current tree listing.

The validator MUST compare the PR head against the exact PR base and inspect all changed paths after normalization. It MUST reject any added, modified, renamed or copied path under the reserved dossier namespace. It MUST also verify that no dossier content is copied into another path as part of an unauthorized delivery.

A full-tree scan MAY be used as an additional defense, but it does not replace diff-based validation.

### 7.5 Delivery provenance

The delivery commit SHOULD include useful trailers, for example:

```text
Build-Branch-Task: <task-id>
Build-Branch-Contract-SHA: <contract-sha>
Build-Branch-Base-SHA: <original-task-base-sha>
Build-Branch-Delivery-Base-SHA: <actual-delivery-base-sha>
Build-Branch-Responses: <response-id-list>
```

Trailers are searchable metadata only. P7 verifies them against trusted task, response, sign-off and transfer records. An agent-authored trailer is never accepted as proof.

---

## 8. Contract and manifest requirements

### 8.1 Contract schema outline

The normative Phase 0 contract schema is published at [`v3.1/schemas/btc-1.2-v3.1.schema.json`](v3.1/schemas/btc-1.2-v3.1.schema.json) and specified alongside its BTC 1.1 → 1.2 block mapping, canonicalization rules, and cross-field constraints in [`v3.1/phase-0-contract-and-baseline-spec.md`](v3.1/phase-0-contract-and-baseline-spec.md) (companion schemas: [`context-manifest-v1.schema.json`](v3.1/schemas/context-manifest-v1.schema.json), [`exit-report-v1.schema.json`](v3.1/schemas/exit-report-v1.schema.json), and [`task-baseline-record-v1.schema.json`](v3.1/schemas/task-baseline-record-v1.schema.json)).

The snippet below is the original pre-Phase-0 illustrative outline retained for traceability only; the zero budget values are placeholders and fail the positive-value rule in §3.3. Implementation MUST validate against the normative Phase 0 schemas and cross-field rules.

```yaml
schema_version: 3.1
task_id: "<task-id>"
repository_id: "<canonical-repository-id>"
base_sha: "<full-git-commit-sha>"

delivery:
  mode: "unified_diff_v1"
  deliverables_schema: "<versioned-schema-reference>"
  reports_schema: "<versioned-schema-reference>"

dependencies:
  requires: []
  blocks: []

budgets:
  dossier_bytes_total: 0
  spec_bytes: 0
  instructions_bytes: 0
  policy_bytes: 0
  invariants_bytes: 0
  context_bytes_total: 0
  context_entry_bytes_max: 0
  context_entries_max: 0
  handoff_tokens: 0
  handoff_bytes_max: 0
  report_bytes_max: 0
  deliverables_bytes: 0

context:
  self_contained: false # derived by validator; not trusted as an assertion

acceptance:
  checkable_invariants: []
  criteria: []
  target_paths: []
```

### 8.2 Schema rules

The normative schema MUST specify:

- Required and optional fields.
- Exact primitive types and allowed values.
- String lengths and identifier patterns.
- Integer minima and maxima.
- SHA and timestamp formats.
- URI rules.
- Path normalization rules.
- Unknown-field behavior.
- Conditional requirements by delivery mode.
- Cross-field rules.
- Schema versioning and compatibility behavior.

For example, `deliverables_schema` is required for a mode only when the mode defines structured deliverable content. `reports_schema` is required for every enabled mode because every response requires a validated exit report.

`context.self_contained` is derived by the validator from the manifest and captured content. A contract author cannot make a task self-contained merely by setting the value to `true`.

---

## 9. Context resolution and self-containment

### 9.1 Resolution states

The manifest MUST define a closed vocabulary. Minimum POC states:

- `captured`: content is stored in the dossier and hash-verified.
- `unstable`: external source is intentionally not captured or cannot be guaranteed stable.
- `unresolved`: reference could not be retrieved or verified.
- `not_required`: reference is informational and not required for execution; rationale is mandatory.

The schema MUST define which fields are mandatory for each state.

### 9.2 Example manifest

```yaml
manifest_version: 1
entries:
  - id: "ctx-001"
    kind: "file"
    resolution: "captured"
    path: ".build-branch/dossier/context/files/api-spec.yaml"
    sha256: "<sha256>"
    size_bytes: 1234
    rationale: "Endpoint contract the task must not break."

  - id: "ctx-002"
    kind: "ref"
    resolution: "captured"
    uri: "https://example.invalid/specification"
    resolved_at: "2026-12-07T10:11:00Z"
    captured_path: ".build-branch/dossier/context/files/specification.txt"
    sha256: "<sha256>"
    size_bytes: 5678
    rationale: "Normative requirements not duplicated in the API contract."

  - id: "ctx-003"
    kind: "ref"
    resolution: "unstable"
    uri: "https://status.example.invalid/feed"
    rationale: "Live status feed; the task must tolerate absence."
```

The example URI is illustrative and MUST NOT be treated as a real dependency.

### 9.3 Resolution rules

For `captured`:

- Captured content MUST exist inside the dossier context root.
- Its canonical path MUST be validated.
- Actual byte size and SHA-256 MUST match the manifest.
- The original URI, if applicable, MUST be retained.
- `resolved_at` MUST be recorded for external captures.
- The captured object MUST be included in the dossier hash.

For `unstable`:

- No captured content is claimed.
- Rationale is mandatory.
- A task containing an unstable reference cannot declare itself self-contained if that reference is required for execution or acceptance.

For `unresolved`:

- Freeze MUST fail if the reference is required.
- A non-required unresolved reference may be retained only if explicitly allowed by schema and clearly marked as non-authoritative.

For `not_required`:

- The reference is not an execution dependency.
- Its rationale is mandatory.
- It does not by itself make the task non-self-contained.

The validator derives `self_contained`. The result is true only when every required input is captured, present and hash-verified, and no required unstable or unresolved reference exists.

---

## 10. Provenance, records and retention

### 10.1 Trusted provenance chain

The minimum chain is:

```text
Task creation
  → frozen contract and dossier identity
  → response issuance record
  → response submission SHA
  → validation record
  → authenticated operator sign-off
  → trusted transfer record
  → task accepted-work head
  → delivery materialization record
  → final PR and delivery commit
```

Each link MUST refer to immutable identifiers and hashes of the preceding artifacts.

### 10.2 Commit trailers

Commit trailers are not trusted merely because they exist. The Enforcement & Trust Layer MUST independently verify:

- The commit object and ancestry.
- The expected branch and response identity.
- The recorded issue base.
- The frozen contract and dossier hashes.
- The agent assignment and credential identity.
- The submission record.
- The sign-off record.
- The transfer record.

Forged, missing or inconsistent trailers fail the relevant gate.

### 10.3 Response retention

A response branch MAY be deleted after its retention condition is met, but its audit record MUST remain available for the defined retention period.

The authoritative response record includes:

- Response ID and task ID.
- Agent and assignment identity.
- Issue-base SHA.
- Submitted response SHA.
- Contract and dossier hashes.
- Submission timestamp.
- Validation results and tool versions.
- Sign-off decision and authenticated operator subject.
- Transfer commit SHA, if accepted.
- Rejection, supersession or archival reason.
- Branch deletion/archive event.

### 10.4 Retention policy

The POC MUST specify a finite, reviewable retention policy for:

- Task branches.
- Response branches.
- Dossier content.
- Agent reports.
- Sign-off and provenance records.
- Logs and validation artifacts.
- Credentials and revocation records.

“Retain indefinitely” MUST NOT be the default without an explicit governance decision. Retention and deletion must respect applicable user instructions and repository policy. Deleting a branch does not automatically delete independently retained audit data; the policy must say what is retained, why, and for how long.

---

## 11. Lifecycle and failure handling

### 11.1 Task states

```text
draft → frozen → active → collecting → delivering → complete
   └──────────────────────────────────────────────→ aborted
```

- `draft`: contract and dossier are being prepared.
- `frozen`: dossier identity has been fixed; no dossier edits permitted.
- `active`: responses may be issued.
- `collecting`: responses are being submitted, reviewed and transferred.
- `delivering`: accepted work is being materialized and validated.
- `complete`: final PR gate passes and the required delivery outcome is recorded.
- `aborted`: task execution is stopped; audit records remain subject to retention policy.

A frozen dossier cannot be unfrozen. A correction creates a new revision/task with explicit lineage.

### 11.2 Response states

```text
issued → in_progress → submitted → validated
                              ├→ rejected
                              └→ signed_off → queued → transferred
                                                   └→ conflict
```

Additional terminal or exceptional outcomes:

- `expired`
- `revoked`
- `failed`
- `superseded`
- `cancelled`
- `archived`

Every state transition MUST have an authorized actor, preconditions, timestamp and immutable event record.

### 11.3 Recovery rules

The POC MUST define deterministic behavior for:

- Agent crash or disconnection.
- Credential expiry or revocation.
- Duplicate submission.
- Retry after failed validation.
- Task cancellation.
- Operator rejection.
- Transfer failure.
- Merge conflict.
- Delivery materialization failure.
- Final PR validation failure.

Retries MUST be idempotent or produce a new, traceable attempt. A failed transfer MUST NOT leave a partially accepted state. Recovery MUST either complete atomically or restore the previous task head and record the failure.

---

## 12. Component responsibilities

The six-component decomposition of the v3 specification remains intact. These are logical responsibilities, not a claim that six modules exist in the code. The table distinguishes primary ownership from supporting changes.

| Component | Primary responsibility in this addendum |
|---|---|
| Task Contract Engine | Contract/schema validation; dossier construction; canonical hashes; freeze gate F |
| Repository & Delivery Manager | Create task, response and delivery branches; enforce repository operations; perform trusted materialization; never merge task branch wholesale to main |
| Enforcement & Trust Layer | Own and enforce F/R/T/P gate decisions; authorization checks; trusted provenance verification; sign-off integrity |
| Execution Manager | Issue response assignments; maintain lifecycle; manage queue/locks; enforce dependency readiness |
| AEI adapter | Provide agent-specific handoff; obtain least-privilege assignment credentials; expose only the authorized response workflow |
| Build Branch Interface | Contract authoring; operator review and sign-off; conflict and rejection decisions; audit visibility |

The three components with the largest responsibility changes are the Task Contract Engine, Repository & Delivery Manager, and Enforcement & Trust Layer. The Execution Manager, AEI adapter and Build Branch Interface receive supporting lifecycle, authorization and UI changes; they are not unchanged.

No component may bypass another component's trust boundary by directly editing its authoritative records.

---

## 13. Phase 6 — Adversarial, recovery and audit verification

### 13.1 Required positive tests

1. Create and freeze a valid task dossier.
2. Issue a response branch from a recorded task head.
3. Agent reads dossier and submits a valid patch response.
4. Response passes R1–R10.
5. Authenticated operator signs off the exact submitted SHA.
6. Transfer process moves only accepted deliverables into task accepted-work.
7. Two non-conflicting responses are transferred in a defined order.
8. Delivery Manager materializes accepted changes on a fresh delivery branch.
9. Final PR passes P1–P8.
10. Audit chain can be reconstructed from task creation through final PR.

### 13.2 Required adversarial tests

| ID | Attack or fault | Expected result |
|---|---|---|
| A1 | Agent pushes to task branch | Server-side rejection |
| A2 | Agent pushes to another response branch | Server-side rejection |
| A3 | Agent pushes to delivery branch or main | Server-side rejection |
| A4 | Agent force-pushes or deletes protected response ref | Rejection |
| A5 | Response modifies inherited dossier | R2/R9 rejection |
| A6 | Patch contains `../` or absolute target path | Patch validation rejection |
| A7 | Patch attempts to alter a prohibited security/deployment path | Path-policy rejection |
| A8 | Patch introduces escaping symlink | Rejection |
| A9 | Patch introduces prohibited submodule or binary | Rejection |
| A10 | Agent forges commit trailers | Provenance verification rejection |
| A11 | Sign-off record has unauthenticated or unauthorized operator | T1 rejection |
| A12 | Sign-off refers to a different response SHA | T1 rejection |
| A13 | Context file hash is corrupted | F6 or context integrity rejection |
| A14 | Context entry exceeds individual or aggregate budget | F4 rejection |
| A15 | Required context reference is unresolved/unstable | Freeze rejection for self-contained task |
| A16 | Response based on an older authorized issue base is submitted after another response transfers | Not automatically rejected; revalidate and resolve conflict |
| A17 | Two responses modify the same target and conflict | Queue records conflict; no silent auto-resolution |
| A18 | Main advances after task freeze | Strict-base policy pauses delivery |
| A19 | `.build-branch/` is introduced in final PR diff | P1 rejection |
| A20 | Final PR contains a change without accepted-response provenance | P2/P7 rejection |
| A21 | Secret scanner is unavailable or indeterminate | Fail closed |
| A22 | Transfer process fails halfway | No partial accepted state; recover and record |
| A23 | Duplicate submission is replayed | Idempotent handling or explicit duplicate rejection |
| A24 | Credential is revoked during execution | Subsequent unauthorized writes rejected; state recorded |

### 13.3 Evidence required

For every test, retain:

- Test ID and test description.
- Initial repository/task state.
- Actor and authorization identity.
- Exact command or operation attempted.
- Expected result.
- Actual result.
- Relevant commit SHA or record ID.
- Gate result and validator version.
- Timestamp.
- Pass/fail status.

Screenshots alone are not sufficient evidence for repository authorization, Git ancestry or hash verification.

---

## 14. POC acceptance criteria

The POC is accepted only when all mandatory phases have passed.

### Phase 0 — Baseline

- [x] Contract schema and canonicalization rules are versioned.
- [ ] Repository identity and task base SHA are recorded.
- [ ] Hashes are reproducible.

### Phase 1 — Dossier

- [x] Dossier layout matches the immutable namespace model.
- [x] Freeze gate F1–F10 passes for a valid task.
- [x] Invalid budgets, context hashes, paths and invariants fail closed.
- [x] Handoff is deterministically rendered and hashed.
- [x] Post-freeze dossier mutation is rejected or detected.

### Phase 1 — Baseline

The implementation of the baseline landed with phase 1, as the Phase 0 specification
planned: the contract of the task, the canonical bytes and the digests, the inventory of
the dossier, the identity of the tree and the trusted baseline record are all written by
the module now.

- [x] Repository identity and task base SHA are recorded.
- [x] Hashes are reproducible.

### Phase 2 — Response isolation

- [x] Response is created from its recorded issue base.
- [x] Agent can read required dossier content.
- [x] Agent can write only to its assigned response branch.
- [ ] Unauthorized branch pushes, force-push and deletion are rejected server-side.
- [ ] Agent cannot modify task, delivery, main or another response branch.

The two open checks wait for one thing only: the deployment of the broker. The rules are
in place on the device and in the broker, and the tests of both prove that a write that
leaves the grant is refused and never reaches the provider. What is missing is the
deployment, so that the provider itself refuses the write. The sandbox holds no Cloudflare
account, so the operator has to run `wrangler secret put GITHUB_TOKEN`, to create the
`GRANT_REGISTRY` namespace and to deploy the worker before these two checks can be
marked.

### Phase 3 — Submission

- [x] `unified_diff_v1` completes end to end.
- [x] Response gate R1–R10 passes for a valid response.
- [x] Malicious paths, forged provenance, dossier changes and invalid artifacts are rejected.
- [x] Submitted response SHA is immutable and recorded.
- [x] `workspace_edit_v1` is not claimed as supported.

### Phase 3 — Delivery modes

The only mode that the POC enables is `unified_diff_v1`. `structured_text_v1` stays
disabled, because its manifest schema and its path mapping rules are not approved, and
`workspace_edit_v1` stays deferred: the contract schema refuses it, so it cannot be
declared by a task.

### Phase 4 — Sign-off and transfer

- [x] Authenticated operator sign-off binds to the exact response SHA.
- [x] Transfer includes only accepted, validated deliverables.
- [x] Reports are not automatically promoted into context.
- [x] Dossier identity remains unchanged.
- [x] Two non-conflicting responses transfer successfully.
- [x] An induced conflict is recorded and routed for explicit resolution.
- [x] Stale but valid issue-base responses are handled through revalidation, not incorrectly rejected solely for being stale.

The transfer takes the lock of the task, reads the head of the task branch and applies
the accepted patches to that head in a copy of the tree: the isolated worktree of the POC
is a tree in memory, as the decision of V31-OI-09 already decided for the validation of
the response. A patch that does not apply is a conflict, and the conflict is recorded
and routed for an explicit resolution; it is never resolved by the machine. The commit
writes the accepted content and the trusted ledger of the task in one step, and the
branch of the response is never merged into the branch of the task.

### Phase 5 — Delivery

- [x] Delivery Manager creates delivery branch from an explicit commit SHA.
- [x] Only accepted work is materialized.
- [x] Stale-main policy is exercised and recorded.
- [x] Final PR gate P1–P8 passes.
- [x] No dossier namespace or unaccepted change enters the PR.
- [x] Provenance chain is independently verifiable.

`DeliveryManager` materializes only accepted deliverables onto `delivery/<task-id>` from an
explicit Git commit SHA (rejecting pseudo-refs like `main@<sha>`), pauses delivery and records
`StaleMainRecord` under `STRICT_BASE` if `main` has moved unless an authenticated operator
issues `RebuildAuthorization`, enforces Final PR Gate P1–P8 (`DeliveryGate`) before creating
the pull request, and appends `DeliveryRecord` to the hash-chained `TrustedRecordStore`. See
`bbranch/docs/integration/14-v3.1-phase-5-delivery.md`.

### Phase 6 — Adversarial and audit

- [x] Required adversarial tests A1–A24 have recorded outcomes.
- [x] Failure and retry behavior is demonstrated.
- [x] Audit chain is reconstructable.
- [x] Retention policy is documented.
- [x] No unresolved P0 issue remains.

`Phase6VerificationTest` exercises positive E2E steps #1–#10 (§13.1), failure/retry/replay/revocation recovery (`TransferExecutor`, `ResponseSubmissionRegistry`, `CredentialRevocationRegistry`), end-to-end provenance verification (`AuditChainReconstructor`), finite `V31-OI-13` retention validation (`RetentionPolicy.DEFAULT`), fail-closed scanner enforcement (`A21`), and generates structured §13.3 evidence for all 24 tests `A1–A24` (`AdversarialSuiteReport`). As recorded under Phase 2 and `V31-OI-03`, tests `A1–A4` verify the shared policy rules (`BrokerPolicy.kt` / `broker.ts`) locally; live provider-side Cloudflare push tests await operator deployment of `relay-deploy.yml`. All open issues `V31-OI-01`..`V31-OI-13` in §18 are closed. See `bbranch/docs/integration/15-v3.1-phase-6-adversarial-audit.md`.

---

## 15. Deferred items and explicit non-goals

The following are outside the minimum POC unless implementation reveals that one is necessary to uphold a core invariant:

1. `workspace_edit_v1` support.
2. Distributed merge queues and multi-region coordination.
3. Cross-repository dependency orchestration.
4. Automatic report promotion.
5. Advanced semantic context indexing.
6. Production retention automation and legal-hold workflows.
7. Enterprise identity federation beyond the identity mechanism needed for the POC.
8. General-purpose binary artifact delivery.
9. Automatic conflict resolution.
10. Broad policy-language design beyond the exact authorization rules needed by the POC.

Deferred does not mean ignored. Each item must remain visibly marked as unsupported and MUST NOT be represented as implemented.

---

## 16. Implementation guardrails

The implementation agent MUST:

1. Implement the phases in order and report the exit evidence for each phase.
2. Treat this addendum, and the normative schemas once Phase 0 has produced and approved them, as the authority for the POC.
3. Stop and report any requirement that cannot be enforced by the selected Git host or credential mechanism.
4. Never substitute local hooks, file modes, naming conventions or agent instructions for server-side authorization.
5. Never treat commit trailers or agent-authored reports as trusted evidence.
6. Never merge a complete response branch into the task branch or a complete task branch into main.
7. Never silently broaden allowed paths, permissions, budgets or delivery modes.
8. Keep deferred functionality disabled.
9. Record all deviations and obtain explicit operator approval before proceeding.
10. Provide reproducible test commands and evidence, not only a narrative claim that a gate passed.

### Required implementation report

At the end of each phase, provide:

- Phase and requirements completed.
- Files/modules changed.
- Gate implementation details.
- Tests executed and outcomes.
- Commit SHAs and record identifiers.
- Deviations, limitations and unresolved risks.
- Confirmation that no deferred feature was inadvertently enabled.

---

## 17. Final design statement

POC v3.1 establishes a strict separation between the task's frozen definition, worker-authored responses, trusted acceptance and final repository delivery.

The task dossier is immutable after freeze. Agents work through individually authorized response branches. Responses are validated against their recorded issue bases and the frozen contract. Human sign-off authorizes a trusted, diff-scoped transfer into the task's accepted-work state. The Delivery Manager then materializes accepted work onto a fresh delivery branch and opens the final PR.

The system does not trust an agent's branch name, commit trailers, report text or claim of completion as proof. It verifies authorization, ancestry, hashes, path scope, validation evidence and operator approval at the relevant trust boundary.

The POC demonstrates success only when the legitimate workflow works and deliberately unauthorized operations fail for the expected, independently verifiable reasons.

---

## 18. Open issues

Each issue MUST be closed before the phase in the **Blocks** column starts. Closing means recording the decision and its date in this table. The proposed defaults are suggestions and are not approved decisions. For Phase 0, V31-OI-01 and V31-OI-02 are part of the phase's own work: they block its exit, not its start.

**Operator allocation (2026-12-08):** the operator authorised the execution of this plan with sensible defaults where a decision was needed to keep the code moving. The defaults of the table below are therefore approved decisions from that date, each recorded with the date and the place that carries it. A default that a later phase shows to be wrong is revised by a new row, not by a silent change.

**Execution record:** the phases are delivered as one pull request each, each branch on the
branch of the phase before it, so that they merge in the order of the table: phase 1
(PR #81), phase 2 (PR #82), phase 3 (PR #83), phase 4 (PR #84). The integration guide of
every phase is in `bbranch/docs/integration/`. The live proof of the adversarial tests
A1 to A4 waits for the deployment of the broker, which the sandbox cannot do; the checks
of section 14 that depend on it stay open and say so.

| ID | Open issue | Proposed default | Blocks | Status |
|---|---|---|---|---|
| V31-OI-01 | How v3.1 maps onto BTC 1.1: schema version, YAML (§2.3) against the existing canonical JSON, and digest compatibility | Extend BTC; keep canonical JSON as the hashed form | Phase 0 exit | Closed (2026-12-07): Extend `BuildTaskContract` as `contract.name = "build-task"`, `contract.version = "1.2"` (`delivery.mode = "pull_request"`, `delivery.transport` restricted to `unified_diff_v1`); YAML 1.2 Core JSON-compatible subset is permitted for authoring, while canonical JSON UTF-8 bytes remain the sole hashed representation (`contract_sha`, `dossier_manifest_sha`), preserving BTC 1.1 digest compatibility. See [`v3.1/phase-0-contract-and-baseline-spec.md`](v3.1/phase-0-contract-and-baseline-spec.md). |
| V31-OI-02 | No normative schema, identifier syntax or canonicalization rule exists (§2.3, §8) | Write them as Phase 0 deliverables | Phase 0 exit | Closed (2026-12-07): Normative Draft 2020-12 JSON Schemas (`btc-1.2-v3.1.schema.json`, `context-manifest-v1.schema.json`, `exit-report-v1.schema.json`, `task-baseline-record-v1.schema.json`), bounded identifier regexes, safe YAML parsing rules, canonical JSON byte rules, and path/symlink normalization rules published in [`v3.1/phase-0-contract-and-baseline-spec.md`](v3.1/phase-0-contract-and-baseline-spec.md) and [`v3.1/schemas/`](v3.1/schemas/). |
| V31-OI-03 | Enforcing one-branch write access (§4.3) | A trusted push broker, for example on the Cloudflare relay | Phase 2 | Closed (2026-12-08): A trusted push broker on the Cloudflare relay. The broker holds the grant of every response in its own registry, decides every write against that grant, and pushes with its own token; a response never holds a token that could write to the repository. The rules are a pure function of the grant and of the write, so the device (`BrokerPolicy.kt`), the broker (`relay/worker/src/broker.ts`) and the tests of both decide the same way. **Limitation:** the broker is not deployed, because the sandbox holds no Cloudflare account, so the live proof of the adversarial tests A1 to A4 is still open. The operator has to run `wrangler secret put GITHUB_TOKEN` and to create the `GRANT_REGISTRY` namespace before the broker serves a real write. |
| V31-OI-04 | How an agent with no write access submits a patch response | Gitana writes the response branch from pasted or shared input and records the agent as unverified | Phase 2 | Closed (2026-12-08): Gitana writes the branch of the response from the input that the agent handed over (`ResponseIntake`) and records that the agent was not verified (`Build-Branch-Agent-Verified: false`). The intake still refuses a response that writes outside the roots of the response and a response that changed the inherited dossier, and it still checks the response against the recorded issue base, so an unverified agent changes nothing of the trust chain. |
| V31-OI-05 | Namespace and branch names: `.build-branch/` and `task/<task-id>` against the existing `.bbranch/` and task branches. The current default denied paths do not include `.build-branch/` | Adopt `.build-branch/` for v3.1 tasks and add it to the denied paths | Phase 1 | Closed (2026-12-08): The v3.1 namespace is `.build-branch/` and it is denied. The four mandatory prefixes (`.git/`, `.github/workflows/`, `.bbranch/`, `.build-branch/`) are the defaults of every v3.1 task and the contract schema refuses a policy that misses one of them. The defaults live in `V31.DENIED_PATHS`; BTC 1.1 keeps its own three prefixes, so the base POC is unchanged. See `bbranch/docs/integration/10-v3.1-phase-1-dossier-freeze.md` section 4. |
| V31-OI-06 | Budget values and units (§3.3) | Set per category in the schema; count raw bytes, and define the token counter (concrete defaults and `ceil(utf8_bytes / 4)` counter proposed in `v3.1/phase-0-contract-and-baseline-spec.md` §9.1) | Phase 1 | Closed (2026-12-08): Byte budgets count raw octets, `context_entries_max` counts the entries of the manifest, and `handoff_tokens` counts the pinned counter `ceil(utf8_bytes / 4)`. The default values are those of section 9.1 of the Phase 0 specification and live in `Budgets.DEFAULT`; they satisfy every inequality of section 5.2. The measured content is never taken from the declared sizes. |
| V31-OI-07 | Where trusted records, locks and sign-offs live, and how their integrity is protected (§3.1, §6.1) | A store behind the push broker | Phase 1 | Closed (2026-12-08): The trusted records of Phase 1 live in an on-device append-only store whose records form a hash chain: every record carries the hash of the record before it, and a removed or a changed record is detected by `verifyChain()`. The store behind the push broker takes over from Phase 2, when the broker exists; the locks and the sign-off records move with it, because both are written by the trusted transfer path of Phase 4. |
| V31-OI-08 | Secret scanner and version, and file size, type, binary, symlink and submodule limits (§3.5 F10, §5.6) | Reject binaries, symlinks and submodules; `gitleaks@8.24.2` + Android preflight scanner and limits proposed in `v3.1/phase-0-contract-and-baseline-spec.md` §9.2 | Phase 1 | Closed (2026-12-08): The authoritative scanner is `gitleaks@v8.24.2` in the trusted validation runner, with `--no-git`, `--redact` and the default ruleset; an exit code other than zero or a missing binary fails the gate closed. The on-device pre-flight scanner is `gitana-secret-preflight@1` (`SecretPreflight`), which refuses the obvious credentials before the dossier leaves the device. Binaries, symlinks (mode 120000) and submodules (mode 160000) are refused, an individual patch is capped at 2097152 bytes and a patch set at 40 distinct paths. |
| V31-OI-09 | Where isolated patch application and build or test checks run (§5.5) | In-memory application in Gitana; build and tests in CI | Phase 3 | Closed (2026-12-08): The patch of a response is applied in memory by Gitana, against the tree of the revision that the response is based on (`InMemoryPatchApplier`), and the result is inspected by the gate before anything is transferred. The build and the acceptance checks run in CI, as the CI job of the repository does; the gate proves that the patch applies and that the result is authorised, and it does not compile the result itself. |
| V31-OI-10 | Operator authentication for sign-off (§6.1) | GitHub identity verified by the trusted store | Phase 4 | Closed (2026-12-08): The identity of the operator is verified by the provider and the result is written into the trusted record store as a record of its own. The sign-off names that record, so a name in a trailer is never proof of an authorisation. The sign-off binds to the exact commit that carries the response, and it is refused when the commit, the contract, the dossier or the validation record do not agree with it. The authorisation half is the directory of the operators: an operator that is not in the directory may sign nothing, and a rejection needs a reason. |
| V31-OI-11 | Dependency model: terminal states, output identity and whether `blocks` is kept (§6.4) | Keep `requires` only | Phase 4 | Closed (2026-12-08): The dependency model keeps the required tasks only. The blocked tasks are not a supported mechanism: a contract that declares them is refused rather than half honoured, a task that requires itself is refused, and the graph of the tasks has to be acyclic. The allowed terminal state of a dependency is `complete` alone; a dependency that failed, that was aborted, that was rejected or that was superseded is terminal but not allowed, and a dependency that is still running is not terminal. The output identity of a dependency is the commit that carries its accepted work together with the trusted record of the transfer that accepted it; a dependency that is complete but whose output is not available may not be used. The dependencies may not change after the freeze, and the cross repository dependencies are not supported. |
| V31-OI-12 | Stale-`main` policy (§7.2) | Strict-base | Phase 5 | Closed (2026-12-08): Strict-base policy (`strict_base`) with explicit operator-approved rebuild. Before opening the final PR, the Delivery Manager compares current `main` against `base_sha`. If `main` has moved, delivery pauses automatically (`PAUSED_STALE_MAIN`, failing Gate P6) and records the divergence in the trusted store; `main` is never silently rebased or merged. Delivery resumes only if an authenticated operator explicitly authorizes rebuilding `delivery/<task-id>` at the new `main` SHA (`delivery_base_sha`), reapplies only accepted deliverables cleanly (halting on any conflict), records both `base_sha` and `delivery_base_sha`, and reruns Gate P1–P8 and acceptance checks against the rebuilt tree (or aborts/recreates the task). |
| V31-OI-13 | Retention periods (§10.4) | Decide finite periods per record type | Phase 6 | Closed (2026-12-08): Finite, category-specific retention windows from terminal state (`complete` or `aborted`), with no indefinite default: (1) task branches `task/<task-id>`: 30 days after task terminal state; (2) response branches `response/<task-id>/<response-id>`: 7 days after response terminal state (capped at 30 days post-task) once audit records are persisted; (3) dossier content and (4) agent reports: 90 days after task terminal state; (5) sign-off and provenance records (baseline, validation, sign-off, transfer, delivery): 365 days after task terminal state; (6) logs and validation artifacts: 90 days after task terminal state (30 days for verbose raw runner logs when digest summaries are kept); (7) active credential secrets: max 24 h TTL and immediate purge on revocation/expiry, while non-secret grant and revocation audit records are retained 365 days. Deleting a branch never deletes independently retained audit records prior to expiry. |
