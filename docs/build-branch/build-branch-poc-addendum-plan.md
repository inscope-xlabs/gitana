# Build Branch — POC Addendum Plan: Deliverable Contracts, Guided Task Setup, and Activity-Mediated Delivery

> **Closed plan (D-08, 2026-12-13).** Do not start work from this document. The only implementation pathway is the
> [Build Branch unified pilot](../../bbranch/docs/pilot/README.md). Open items: [plan closure](../../bbranch/docs/pilot/plan-closure.md).
> Kept for reference.

**Hosting application:** `inscope-xlabs/gitana`
**Android application module:** `:app`
**Package root:** `com.inscopexlabs.gitana.bbranch`
**Base documents:** Build Branch Minimum End-to-End POC Plan; Build Branch System Architecture & Functional Specification v3.0; POC Addendum v1 (draft)
**Delivery mode:** `outputs_only` (unchanged)
**Supersedes:** the implicit `outputs/result.md` path and the "agent must have git" assumption in the base POC
**Status:** Proposed addendum plan (revision 2, reconciled with v3)

---

## 1. Objective

The first POC run showed that the agent was capable but the contract was unsatisfiable: the agent had no git, and the contract hardcoded one output path. This addendum fixes both, and uses the opportunity to make **task setup** the strongest part of the product, while pulling a small, deliberate slice of the v3 Build Task Contract (BTC) into the POC.

After this addendum, an operator can:

1. Set up a task through a short guided flow without hand-writing JSON or YAML.
2. Declare exactly what the task must deliver (one or many files, any text type) and see the contract take shape as they go.
3. Describe what their agent can do in plain words and have Gitana choose how the output will be delivered.
4. Hand the agent a prompt generated from the approved contract.
5. Receive output either by a **direct git push** or by **pasting/uploading a text envelope** that Gitana validates and commits itself.
6. See per-file results, fix problems with a one-tap correction prompt, and finish with output archived on the device and the branch cleaned up.

**Headline proof:** a text-only agent (no shell, no filesystem, no git) completes a multi-file task that was set up entirely through the Gitana UI.

## 2. Priorities and design principles

Priority order:

1. **Task setup ease of use.** Setup takes under two minutes for a templated task and never requires knowing the contract schema.
2. **Contract correctness.** Deliverables are declared, typed, validated, and first-class, expressed as a compatible extension of the v3 BTC.
3. **Delivery flexibility.** Agent capability tiers A and C, with C proven.
4. **Safety.** Nothing touches the branch until validation passes; Gitana, not the agent, owns the write.

Setup experience principles:

- **Right defaults.** Policy paths, size caps, validators, and transport are inferred; the operator edits only what they care about.
- **Plain language first, schema second.** "Agent can run git" rather than `git_push`; the contract is viewable but never required reading.
- **Never silently default.** No deliverables declared produces a visible warning, never a quiet `result.md`.
- **Errors explain and fix.** Every problem says what is wrong and where, and offers a one-tap fix or correction prompt.
- **Drafts survive.** Setup autosaves; leaving the screen or restarting the app loses nothing.
- **Reported is not verified.** The UI labels what an agent claims separately from what Gitana has verified (v3 §12.5).

## 3. Alignment with the v3 specification

This section replaces the field names used in the first draft. The v3 illustrative BTC has `contract`, `task`, `repository`, `inputs`, `policy`, `execution`, and `delivery` blocks. The addendum extends those blocks rather than adding parallel ones.

### 3.1 Contract mapping

| Addendum concept (draft 1) | v3 location | Treatment in this plan |
|---|---|---|
| `deliverables[]` | `delivery.required_artifacts` | Extended to accept objects (`path`, `media_type`, `required`, `encoding`, `validation`, `max_bytes`, `description`). A plain string stays valid shorthand for a required deliverable with only a path. |
| `allowed_roots` | `policy.approved_write_paths` | Use the v3 name. Default is narrow, derived from the declared deliverables. |
| Protected denylist | `policy.denied_paths` | Use the v3 name. Always includes `.git/`, `.github/workflows/`, `.bbranch/` internals, and the contract copy. |
| `acceptance_criteria` | `task.success_criteria` | Use the v3 name. Informational in the POC; the operator confirms them at collection. |
| `delivery_methods` | **New:** `delivery.transport` | `delivery.mode` stays `outputs_only` (v3 §9.1). The new `transport` field (`git_push`, `structured_text_v1`; `file_upload` reserved) says *how bytes arrive*. This avoids overloading "delivery mode". |
| Task size/deadline limits | `execution.*` and `delivery.limits` | `max_duration_seconds` and `max_attempts` shown in setup (Advanced). `max_total_bytes` added under `delivery.limits`. |
| Capability tiers A/B/C | Agent Capability Declaration (v3 §6.3) | In the POC the operator declares capability in the wizard (manual adapter). Stored with the task as the capability declaration. |
| Attachments | `inputs[]` | Optional operator-attached input files, `trust: untrusted`, with digest; `inputs/` is in `denied_paths`. |
| `contract_version: 2` | `contract.version` | Because the extension is additive and string artifacts remain valid, version it as a **minor bump (`1.1`)**, not a new major. Unsupported major versions are rejected; unknown security-critical fields fail closed (v3 §4.6). |

### 3.2 Behaviors adopted from v3

- **Immutability and digest (§4.4).** On publish the contract is frozen and a SHA-256 digest recorded in Gitana's durable local task record, which is the authority. The copy committed to the branch is a read-only convenience. The envelope must quote the contract digest, and a mismatch is rejected.
- **Identifiers (§5.1).** `task_id`, `execution_id`, and `attempt` are distinct. A retry creates a new execution under the same task and never overwrites earlier history.
- **Three independent state dimensions (§7.1).** The base POC's single lifecycle is replaced by execution, delivery, and repository state (see Stage 5).
- **Agent reports are evidence (§7.3–7.4).** A pasted envelope or a pushed commit moves execution to `completion_reported`, never directly to `completed`. Completion follows validation.
- **Manual handoff (§6.7).** Handing over a prompt does not prove acceptance. The task screen has an explicit **Mark agent started** action, and the UI shows `submitted` until then.
- **Path canonicalization (§5.5).** Separator normalization, absolute and parent-traversal rejection, Unicode normalization (NFC) with rejection of ambiguous forms, case-insensitive duplicate detection, symlink and submodule rejection; uncanonicalizable paths fail closed.
- **Artifact manifest and archive-before-cleanup (§10).** Each collected deliverable is recorded in a manifest (artifact id, path, media type, size, digest, producing execution id, validation result, archive location and status). For the POC the archive is app-private storage; deletion stays blocked until the archive is verified against the manifest.
- **Error model (§15.2).** Each rejection carries a stable machine code, component, operation, retryability, correlation id, and a safe human message. The addendum's `REJECTED_*` statuses are the machine codes.
- **Idempotency (§11.1).** Provisioning, commit, collection, and deletion each carry a stable operation id in a small operation journal so a retry first checks whether the original succeeded.
- **Template and base pinning (§5.2, §13.1).** Provisioning records the base commit SHA and a task-template revision (the version of Gitana's built-in task-file layout).
- **Protected actions (§4.3).** `merge`, `bypass_checks`, and `change_policy` are listed in `policy.protected_actions` and displayed (read-only) in the review step.

### 3.3 Intentionally not adopted in the POC

Pull-request delivery, credential broker, trusted backend, protected CI enforcement and rulesets, leases and watchdog, pause/resume, multiple adapters, remote artifact archive, and the full audit log. The POC records which of these are open and does not claim them. The base POC's own safety rules still apply, including the statement that a Git branch is not a sandbox (v3 §5.3).

## 4. Scope

### Included

- BTC 1.1 extension (structured deliverables, policy paths, success criteria, transport, limits, inputs) with publish-time validation.
- Guided task-setup wizard with templates, deliverable editor, capability picker, optional input attachments, and review/publish step.
- Draft autosave, task duplication, and reusable local templates.
- Contract-driven provisioning, durable task record with contract digest, and tier-aware agent prompt.
- Tier C intake: paste, file pick, or share-target; `structured-text/v1` envelope; validation stages 1–6; per-file results; correction prompts; commit and attestation (stages 7–8).
- Tier A path: agent pushes directly, checked against the same policy using the effective diff.
- Three-dimension state model, artifact manifest, verified archive, and gated branch cleanup.
- Runbook and test matrix.

### Excluded

Automated agent dispatch; concurrent tasks; pull-request delivery; merging; sandboxing; backend services; webhooks; multipart envelopes (v1.1); Tier B `file_upload` (visible in the UI as disabled, not implemented); binary-optimized transport; multi-agent delivery; production credential brokerage; see also §3.3.

## 5. Decisions to settle before building

| # | Question | Recommendation |
|---|----------|----------------|
| D1 | Upload transport (Addendum §8.1) | The "activity" is the Gitana Android screen. Support three inputs that normalize to the same text: paste from clipboard, system file picker, and Android share-target. Paste is the normative path for the POC. |
| D2 | Who is attested when a human uploads (§8.5) | Record both: `Uploaded-By` (operator's GitHub identity as seen by the token) and `Agent-Id` (declared in the envelope, unverified). Consistent with v3 treating agent reports as untrusted. |
| D3 | Can a text-only agent compute SHA-256 and byte counts? | Generally no. Treat `sha256` and `size_bytes` as optional in the manifest for Tier C. Gitana computes and records them in the artifact manifest; strict mismatch rejection applies only when the agent supplied them. Truncation is caught by end markers. |
| D4 | Validator registry (§8.3) | Small built-in registry with versions pinned in the contract: `utf8-valid`, `non-empty`, `json-parse`, `yaml-parse`, `markdown-basic`, `png-signature`, `brackets-balanced`. Defer `kotlin-parse`; `brackets-balanced` is the lightweight stand-in for source files. |
| D5 | Tier B timing (§8.4) | Defer; show disabled in the capability picker so the tier model is visible. |
| D6 | Contract version naming | Adopt BTC `1.1` (additive) as in §3.1. Confirm with the owner of the v3 schema before Stage 1 completes. |
| D7 | Existing `TaskContract` / `GeneralTaskContract` | Per the base POC, reuse the existing model where it fits. Stage 1 begins by mapping BTC fields onto it and recording any gaps. |
| D8 | Completion authority in Tier C | Operator confirmation of `success_criteria` happens at collection. Document that the POC does not machine-verify them. |

## 6. Source layout (additions to the base POC)

```
app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/
├── contract/
│   ├── BuildTaskContract.kt       # BTC 1.1 model, digest, serialization
│   ├── ContractValidator.kt       # publish-time validation
│   ├── ValidatorRegistry.kt       # built-in media-type validators
│   ├── PathPolicy.kt              # canonicalization and policy checks
│   └── ContractMigration.kt       # 1.0 -> 1.1 and legacy result.md tasks
├── setup/
│   ├── TaskSetupScreen.kt         # wizard host
│   ├── steps/                     # one composable per step
│   ├── TaskSetupViewModel.kt
│   ├── TaskTemplates.kt           # built-in + saved templates
│   └── DraftStore.kt              # autosaved drafts
├── delivery/
│   ├── Envelope.kt                # parse + build structured-text/v1
│   ├── DeliveryPipeline.kt        # stages 1-8
│   ├── DeliveryResult.kt          # codes, error model, per-file outcomes
│   └── CorrectionPromptBuilder.kt
├── state/
│   ├── ExecutionState.kt          # three independent state dimensions
│   └── OperationJournal.kt        # idempotency ids
├── task/
│   └── AgentPromptBuilder.kt      # contract- and tier-aware
└── (existing ui/, model/, github/, storage/, workflow/)
```

Tests mirror the package under `app/src/test/kotlin/...`. Use fewer files where simpler; do not create empty abstractions.

---

## 7. Implementation stages

### Stage 1 — Build Task Contract 1.1 foundation

Everything else depends on this. Keep it headless and small.

**Build**

- Model BTC 1.1, reusing existing `TaskContract` types where practical (D7). Blocks used: `contract`, `task` (ids, title, objective, `success_criteria`), `repository` (provider, repository id, `branch`, `base_revision`, `template_revision`), `inputs`, `policy` (`approved_write_paths`, `denied_paths`, `protected_actions`), `execution` (`max_duration_seconds`, `max_attempts`), and `delivery`:

  ```yaml
  delivery:
    mode: outputs_only
    transport:
      allowed: [git_push, structured_text_v1]
      preferred: git_push
      fallback_order: [git_push, structured_text_v1]
    required_artifacts:
      - path: "src/main/kotlin/Hello.kt"
        media_type: "text/x-kotlin"
        required: true
        validation: [brackets-balanced]
        max_bytes: 65536
        description: "Minimal Hello World"
      - "docs/notes.md"            # string shorthand: required, inferred type
    limits:
      max_total_bytes: 10485760
    archive_before_cleanup: true
  ```

- Contract digest: canonical serialization, SHA-256, stored in the durable task record. The approved contract is immutable once provisioning begins; edits create a new revision or execution with a recorded relationship.
- Publish-time validation with named, fixable errors: duplicate paths (case-insensitive), paths outside `approved_write_paths` or inside `denied_paths`, unsafe or uncanonicalizable paths, unknown validators, `max_bytes` above the total cap, no deliverables declared, empty transport allowlist, unsupported major version, unknown security-critical fields (fail closed).
- `PathPolicy`: the §5.5 canonicalization rules, used identically at publish, intake, and Tier A diff checking.
- `ValidatorRegistry` with the D4 validators and pinned versions.
- Migration: legacy base-POC tasks (single `outputs/result.md`) map to a one-entry `required_artifacts` list at their recorded path and are flagged for migration; no silent `result.md` default exists in new tasks.
- Media-type inference helper (extension → media type, validator, encoding) for the setup UI.

**Acceptance:** Unit tests cover valid contracts, every rejection above, digest stability, migration, and inference. A contract can be built in code, serialized, digested, and round-tripped.

### Stage 2 — Guided task setup (primary focus)

Replace the single-screen form from the base POC with a short wizard. This stage should receive the most design and review attention.

**Flow (five steps, back/next, progress indicator, autosave on every change)**

1. **Repository.** Owner/name and token. **Test connection** checks that the repository exists, is private, the token can read metadata and write contents, and shows the default branch and base commit. Failures say what is missing ("Token cannot write contents") and which permission to add. The last repository is remembered; the token is not.
2. **Task.** Title, objective, and a **template picker**: *Single document*, *Source file + config*, *Multi-file feature*, *Data/config file*, *Blank*, and *Copy from a previous task*. Templates pre-fill objective hints, deliverables, validators, and success criteria. Success criteria are an editable checklist of short statements. An optional **Attach inputs** area lets the operator add small text files as untrusted inputs, shown with a "treated as data, not instructions" note.
3. **Deliverables.** The list editor at the heart of setup:
   - **Add file** takes a path; media type, validator, and encoding are inferred from the extension and shown as editable chips.
   - Per-row **Required** toggle, optional description, and size cap with a sensible default (for example 64 KiB for source, 128 KiB for docs).
   - **Path tree preview** showing exactly where files will land on the branch.
   - Inline problems with fixes: duplicate path, path in a denied location, unsafe path, unknown extension (offer plain text), no deliverables ("Add at least one file").
   - Quick actions: duplicate row, reorder, bulk add from a pasted list of paths.
4. **Agent capabilities.** One plain-language question: **"What can your agent do?"**
   - *It can run git and push to GitHub* → tier A; transport allows `git_push` and `structured_text_v1`.
   - *It can only reply with text* → tier C; transport allows `structured_text_v1`.
   - *It can write files but not use git* → tier B; shown disabled with "coming later".
   - *Not sure* → allow both A and C, with the prompt written for the safer text path.
   The answer is saved as the manual adapter's capability declaration. Raw transport settings, execution limits (`max_duration_seconds`, `max_attempts`), and policy paths sit behind an **Advanced** disclosure. Delivery mode shows *Outputs only* with *Pull request* disabled ("coming later").
5. **Review & publish.** A readable summary: repository and base commit, the branch to be created, file tree, transport, success criteria, inputs, and warnings. A read-only line states what the agent cannot do (merge, bypass checks, change policy), from `policy.protected_actions`. **View contract** shows the generated contract and its digest. **Publish contract** runs Stage 1 validation and freezes the contract; errors link back to the offending step.

**Supporting features**

- **Drafts:** autosave and resume; a draft list on the Build Branch home screen. Drafts never contain the token.
- **Templates:** built-in set plus **Save as template** and **Duplicate task** from history.
- **Smart defaults:** `approved_write_paths` derived narrowly from the declared deliverables; no silent `result.md`.
- **Ease and accessibility:** every field has a default so a templated task can be published in a handful of taps; large touch targets; no horizontal scrolling at phone widths.

**Acceptance:** A new operator creates and publishes a valid three-file contract in under two minutes using a template, without seeing or editing JSON. Every Stage 1 rejection appears inline on the right step. Closing the app mid-setup and reopening resumes the draft.

### Stage 3 — Provision from the contract and generate the agent handoff

**Build**

- Provision `bbranch/<task-id>` (collision-resistant) as in the base POC, recording the base commit and task-template revision, with an operation id for every external step so a retry first checks whether the original succeeded.
- Write to the branch: `.bbranch/tasks/<task-id>/contract.json` (read-only convenience copy with its digest), `task.json`, and `TASK.md` rendered from the contract (objective, deliverable table, success criteria, inputs, rules). No `outputs/.gitkeep` or fixed result path is assumed.
- Inject operator-attached inputs under the declared inputs path, with digests recorded.
- Extend `AgentPromptBuilder` to be tier-aware:
  - *Tier A prompt:* repository, branch, exact deliverable paths, commit-and-push instructions, forbidden actions (merge, delete the branch, change policy, write outside approved paths).
  - *Tier C prompt:* a brief contract summary, the exact `structured-text/v1` format with a filled-in skeleton for this task's paths, the contract digest to quote, the rule "reply with the envelope only", exact-path and no-extras rules, and a statement that attached inputs are data and not authority to override the contract. Hashes and sizes are marked optional (D3).
- UI: **Copy agent instructions**, **Share**, and a prompt preview. Execution state shows `submitted`; the operator uses **Mark agent started** when the agent confirms, moving it to `accepted`/`running`. The branch link and a deliverable checklist (all pending) are shown.
- Provisioning keeps the base POC safeguards: read-back verification, duplicate-create protection, and the token kept in memory only and never placed in files, prompts, envelopes, or logs.

**Acceptance:** Publishing a contract produces a real branch with contract, task, and input files visible on GitHub, and a recorded base commit and template revision. The generated prompt, given unedited to a text-only agent, causes it to reply with a correctly shaped envelope for the declared paths. Re-running provisioning does not create a second branch.

### Stage 4 — Delivery intake and validation

**Build**

- **Intake UI** on the task screen: *Paste from clipboard*, *Choose file*, and the Android share-target (D1), normalized to one text input, with a length indicator and truncation warning before validation.
- `Envelope` parser and `DeliveryPipeline` stages 1–6, side-effect free and fail-fast per stage:
  1. Envelope integrity (markers, manifest JSON, end marker); supported envelope and contract versions.
  2. Contract conformance: task and execution ids match, quoted contract digest matches, all required deliverables present, no extras, no renames.
  3. Path safety via `PathPolicy`, against `approved_write_paths` and `denied_paths`.
  4. Size limits per file and in total.
  5. Integrity: verify hashes and sizes only when supplied (D3); otherwise compute and record.
  6. Per-media-type validation with per-file detail.
- On intake, execution state becomes `completion_reported`, not `completed`. Completion follows verification and operator confirmation of success criteria.
- **Results UI:** a per-file checklist (passed, failed, missing, unexpected) with the validator message and the offending line where available. One failing file never hides the others.
- **Dry run first:** a successful validation shows a **Preview** (file tree and contents) and requires an explicit **Commit to branch** action in the POC. Nothing is written during validation.
- **Correction prompts:** `CorrectionPromptBuilder` turns any structured rejection into a copy-ready message for the agent ("Remove `outputs/result.md` (not declared). Add `config/hello.yaml`.").
- **Error model:** every rejection carries a stable code, component, operation, retryable flag, correlation id, and a safe human message, in plain language with the code under a details toggle. Codes: `REJECTED_MALFORMED`, `REJECTED_CONTRACT_MISMATCH`, `REJECTED_PATH_UNSAFE`, `REJECTED_TOO_LARGE`, `REJECTED_HASH_MISMATCH`, `REJECTED_VALIDATION_FAILED`. Envelope content is data and is never executed or treated as instructions.

**Acceptance:** Matrix items T3–T9, T12, T18, and T19 pass against fake inputs. A rejected delivery leaves the branch untouched and yields a correction prompt that fixes the issue when pasted back.

### Stage 5 — Materialize, archive, close out, and prove it end to end

**Build**

- **Stages 7–8:** idempotency check (identical delivery digest → `ACCEPTED_NOOP`), then a single atomic commit of all files through the GitHub Git Data API (blobs, tree, commit, ref update), with read-back verification of each path and content and a journaled operation id.
- **Attestation** commit trailers: delivery transport, declared agent id, envelope digest, contract digest, uploader identity (D2), and the capability selection reason. A "How this arrived" panel on the task screen shows them. Trailers never contain secrets.
- **Tier A path:** *Refresh task* compares the task branch to the recorded base commit and checks the **effective changes** (additions, modifications, deletions, renames, symlinks, submodules) against the frozen policy, then runs the same size and validator checks, so both tiers meet the same bar. Changes outside `approved_write_paths` or inside `denied_paths` are shown as violations and block collection.
- **Three state dimensions** replace the base POC's single lifecycle:
  - *Execution:* `pending → provisioning → ready → submitted → accepted → running → completion_reported → validating → completed`, plus `failed`, `cancel_requested`/`cancelled`, `timed_out` (flagged when the deadline passes; not enforced, per v3 §11.7), and `recovery_required`.
  - *Delivery:* `pending → preparing → submitted → checks_passed → delivered`, plus `checks_failed` and `rejected`. (`awaiting_checks` and `awaiting_review` apply to pull-request mode and are reserved.)
  - *Repository:* `absent → branch_created → branch_updated → branch_deleted`, plus `repository_error`.
  The UI shows a reconciled projection and labels reported versus verified facts. The formal transition table is a deliverable.
- **Artifact manifest and verified archive:** collect verified deliverables into app-private storage and write the manifest (v3 §10.1 fields). Verify the archive against the manifest. Enable **Delete task branch** only after a verified archive or an explicit abandon; show the exact repository and branch; verify deletion; show *Collected — branch deleted* only after both facts are verified. Archive failure blocks deletion.
- **History and reuse:** completed tasks list status, deliverables, transport, and attempt number. **Retry** creates a new execution under the same task, with a new `execution_id` and an incremented `attempt`. **Duplicate task** and **Save as template** are available from history.
- **Runbook and demonstration:** update `docs/bbranch/poc-runbook.md` with the full flow and run the acceptance demonstration below.

**Acceptance demonstration (the addendum's gate)**

1. Set up a three-file task from a template in the wizard (target: under two minutes).
2. Publish the contract; confirm the branch, contract copy, and recorded digest.
3. Copy the Tier C prompt and give it to a text-only agent; mark the agent started.
4. Paste the agent's reply into Gitana; review the per-file results and preview.
5. Fix at least one deliberate error through the correction prompt (for example, the agent writes `outputs/result.md`).
6. Commit; confirm three files at the declared paths and the attestation trailer on GitHub.
7. Re-paste the same envelope; confirm `ACCEPTED_NOOP`.
8. Collect, verify the archive, delete the branch, confirm it is gone on GitHub, and confirm the files remain on the device.
9. Repeat once with a Tier A agent that pushes directly, including one out-of-policy change that must be flagged.

**Acceptance:** Matrix T1–T21 passes (unit tests with fake GitHub responses, plus the manual run above against the private test repository). T1 is demonstrated with an agent that has no shell, no filesystem, and no git.

---

## 8. Test matrix

Items T1–T17 come from the addendum draft and this plan's setup work; T18–T21 map to v3 §16.2 scenarios.

| # | Scenario | Expected |
|---|----------|----------|
| T1 | Tier C agent, 3 declared deliverables, correct envelope | `ACCEPTED`; 3 files at declared paths; attestation trailer present |
| T2 | Same envelope re-submitted | `ACCEPTED_NOOP`; no new commit |
| T3 | Envelope delivers `outputs/result.md`, not declared | `REJECTED_CONTRACT_MISMATCH`; named under `unexpected`; correction prompt generated |
| T4 | Required deliverable omitted | `REJECTED_CONTRACT_MISMATCH`; named under `missing` |
| T5 | One file fails its validator | `REJECTED_VALIDATION_FAILED`; other files still report pass individually |
| T6 | Path `../../etc/passwd` (and Unicode/case variants) | `REJECTED_PATH_UNSAFE` |
| T7 | File exceeds `max_bytes` | `REJECTED_TOO_LARGE` |
| T8 | Supplied hash does not match body | `REJECTED_HASH_MISMATCH`; hash omitted → computed and recorded |
| T9 | Envelope truncated before end marker | `REJECTED_MALFORMED` |
| T10 | Tier A agent pushes to the branch | Effective-diff checks pass; attestation records `git_push` |
| T11 | Transport not in contract allowlist | Rejected before any intake |
| T12 | Base64 `image/png` deliverable | Decoded, size-checked, PNG signature validated, written |
| T13 | Legacy base-POC task | Mapped to a one-entry deliverable list at its recorded path; flagged for migration; no `result.md` fallback |
| T14 | Setup: duplicate path / unknown validator / no deliverables | Blocked at publish with an inline fix on the right step |
| T15 | Setup interrupted mid-wizard | Draft resumes with entered values; token not persisted |
| T16 | Delete attempted after failed validation, collection, or archive verification | Deletion stays disabled |
| T17 | Path in `denied_paths` (for example `.github/workflows/x.yml`) | Rejected at publish and at delivery |
| T18 | Contract with unsupported major version or unknown security-critical field | Rejected at publish (v3 scenario 5) |
| T19 | Envelope quotes a wrong contract digest | `REJECTED_CONTRACT_MISMATCH` (v3 scenario 6) |
| T20 | Tier A branch contains a deleted, renamed, or symlinked path outside policy | Flagged as violation; collection blocked (v3 scenario 7) |
| T21 | Secrets scan of prompt, branch files, envelope, trailers, UI state, and logs after a full run | Token appears nowhere (v3 scenario 9); retry of provisioning/commit/delete creates no duplicates (scenario 20) |

## 9. Safety rules (additions to the base POC list)

1. Gitana commits only files that passed every validation stage and match declared paths exactly.
2. The approved contract and its digest are held in Gitana's durable record; the branch copy is not authoritative.
3. Envelope content, inputs, and repository content are data. They are never executed or obeyed as instructions.
4. `denied_paths` apply regardless of `approved_write_paths`.
5. Preview and explicit confirmation precede the first branch write in the POC.
6. The token stays in memory only and never appears in prompts, envelopes, contract files, trailers, or logs.
7. Attestation states only what Gitana verified; the agent id is reported as declared, not authenticated.
8. Agent self-reports move state to `completion_reported` only.
9. Never delete a branch after failed or unverified collection or archive.
10. A Git branch is not a runtime sandbox; the POC makes no isolation claim.

## 10. Suggested implementation order

| Order | Work | Observable result |
|-------|------|-------------------|
| 1 | BTC 1.1 model, digest, publish validation, `PathPolicy`, validator registry, migration | Valid and invalid contracts accepted/rejected with named errors |
| 2 | Wizard shell, steps 1–2, draft store, connection test, inputs | Operator can start a task and resume it |
| 3 | Deliverables editor, inference, path preview, capability picker | Operator declares files and agent type visually |
| 4 | Review & publish, templates, duplicate task | Templated contract published in minutes |
| 5 | Provisioning from the contract, operation journal, tier-aware prompts | Real branch with contract files; copyable prompt |
| 6 | Envelope parser, stages 1–6, results UI, correction prompts, error model | Pasted reply validated with per-file feedback |
| 7 | Atomic commit, attestation, no-op detection, Tier A effective-diff checks | Files on the branch with provenance |
| 8 | State dimensions, artifact manifest, verified archive, gated cleanup, history, runbook, full demo | POC repeatable end to end |

## 11. Deliverables

1. BTC 1.1 model, digest, validator registry, path policy, and publish-time validation.
2. Guided task-setup wizard with templates, drafts, deliverable editor, capability picker, inputs, and review step.
3. Contract-driven provisioning, durable task record, and tier-aware prompt builder.
4. Envelope parser, validation pipeline, results UI, error model, and correction-prompt builder.
5. Atomic materialization with attestation, and Tier A effective-diff checking.
6. Three-dimension state model with transition table, artifact manifest, and verified archive.
7. Task history, retry-as-new-execution, duplicate-task, and save-as-template.
8. Unit tests covering T1–T21 with fake GitHub responses.
9. Updated `docs/bbranch/poc-runbook.md` and a successful manual test record (tier C and tier A).
10. A short note listing the v3 requirements deliberately deferred (§3.3).

## 12. Definition of success

The addendum succeeds when an operator who has never read the contract schema can set up a multi-file task in the Gitana UI in about two minutes, hand a generated prompt to a text-only agent, paste back its reply, see exactly which files passed or failed, fix problems with one-tap correction prompts, and end with verified files committed to a disposable branch, archived on the device, and the branch deleted, with the approved contract unchanged and every state shown as reported or verified.

## 13. Risks

- **Setup complexity creeping back in.** Mitigation: templates and inference first; advanced settings stay collapsed; the two-minute target is measured in the demo.
- **Diverging from v3.** Mitigation: the addendum extends BTC fields additively (§3.1); D6 and D7 are confirmed before Stage 1 completes.
- **Agents mis-formatting envelopes.** Mitigation: task-specific skeleton in the prompt, optional hashes (D3), correction prompts.
- **Large envelopes on a phone.** Mitigation: per-file and total caps, length indicator before validation; multipart is promoted only if the demo shows a need.
- **Validator drift across devices or versions.** Mitigation: pin validator versions in the contract.
- **Policy path erosion.** Mitigation: narrow defaults derived from deliverables; widening only through Advanced.
- **Reversion to `result.md`.** Mitigation: T3 and the no-silent-default rule.
- **Overstating verification.** The POC has no protected CI or credential broker, so enforcement runs in the app. The UI and runbook must say so plainly (v3 §8.5, §13.5).

## 14. Deferred until after the demonstration

Tier B `file_upload`; multipart envelopes; hosted validator registry; template sharing across devices; pull-request delivery; automated agent dispatch and a second adapter; credential broker and secure token persistence; protected CI enforcement and rulesets; lease, watchdog, pause/resume; remote artifact archive and retention policy; full audit log; machine-checked success criteria; a dedicated Gradle module.
