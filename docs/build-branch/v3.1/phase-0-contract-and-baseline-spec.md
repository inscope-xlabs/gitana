# Build Branch POC v3.1 — Phase 0: Contract and Repository Baseline Specification

**Status:** Normative Phase 0 baseline specification (design deliverable; implementation pending Phase 1+)  
**Version:** `1.2` (BTC v1.2 — POC v3.1 Profile)  
**Parent document:** [`../poc-v3.1-remediation-addendum.md`](../poc-v3.1-remediation-addendum.md) (§2, §8, §9, §18)  
**Resolves:** `V31-OI-01`, `V31-OI-02`  
**Normative language:** “MUST”, “MUST NOT”, “SHOULD”, “SHOULD NOT”, and “MAY” are used as requirements terms per RFC 2119.

---

## 1. Purpose and Scope

This document defines the Phase 0 normative baseline for POC v3.1 of Build Branch (`inscope-xlabs/gitana`, `:bbranch`). It establishes:

1. **BTC Mapping & Versioning (`V31-OI-01`):** How POC v3.1 extends the existing Build Task Contract (BTC) 1.1 model without creating a second contract model, how YAML authoring maps onto canonical JSON hashing, and how digest compatibility is preserved.
2. **Normative Schemas, Identifiers, and Canonicalization (`V31-OI-02`):** Exact JSON Schema Draft 2020-12 definitions, bounded identifier syntaxes, canonical byte serialization rules, path normalization rules, and cross-field validation rules.
3. **Task Creation & Baseline Record:** The immutable provenance record created at task creation/freeze (§2.2).

No application code, build configuration, or workflow is modified by Phase 0. Implementation of these schemas in `:bbranch` begins in Phase 1 after operator confirmation of the open Phase 0/Phase 1 decisions.

### 1.1 Normative Schema Deliverables

| Artifact | Path | Purpose |
|---|---|---|
| Contract schema (BTC 1.2 / v3.1) | [`schemas/btc-1.2-v3.1.schema.json`](schemas/btc-1.2-v3.1.schema.json) | Validates `.build-branch/dossier/contract.yaml` and canonical JSON contract payloads |
| Context manifest schema | [`schemas/context-manifest-v1.schema.json`](schemas/context-manifest-v1.schema.json) | Validates `.build-branch/dossier/context/MANIFEST.yaml` |
| Response exit report schema | [`schemas/exit-report-v1.schema.json`](schemas/exit-report-v1.schema.json) | Validates `.build-branch/response/reports/exit.yaml` (`reports_schema: "exit-report/v1"`) |
| Task baseline record schema | [`schemas/task-baseline-record-v1.schema.json`](schemas/task-baseline-record-v1.schema.json) | Validates the trusted task creation / freeze baseline record (§2.2) |

---

## 2. BTC 1.1 to v3.1 Mapping (`V31-OI-01`)

### 2.1 Single Contract Model and Version Numbering

POC v3.1 extends `BuildTaskContract` (`contract.name = "build-task"`). It MUST NOT introduce a parallel contract family.

- **BTC `1.1` (existing flow):** Retained unchanged for existing `.bbranch/` tasks (`outputs_only`, `git_push` / `structured_text_v1` / `unified_diff_v1`).
- **BTC `1.2` (POC v3.1 dossier flow):** Defined as an additive minor version (`contract.name: "build-task"`, `contract.version: "1.2"`).
- **Reconciling illustrative `schema_version: 3.1`:** In `poc-v3.1-remediation-addendum.md` §8.1, `schema_version: 3.1` was illustrative shorthand for the addendum revision. In the normative contract, version identification uses BTC's existing `contract.name` + `contract.version` block (`"1.2"`).
- **Backward safety:** Because existing BTC 1.1 parsers check `SUPPORTED_CONTRACT_MAJOR == 1` and `minor <= SUPPORTED_CONTRACT_MINOR (1)` and fail closed on `minor > 1` (`UNSUPPORTED_MINOR_VERSION`), an un-upgraded BTC 1.1 parser will automatically reject a `1.2` contract rather than misinterpreting v3.1 dossier rules.
- **Compatibility rule:** Unsupported major versions (`major != 1`) MUST be rejected. Unknown minor versions (`1.x` where `x > 2`) MUST be rejected. Within `1.2`, `additionalProperties: false` applies to **every** object in the contract (fail closed on all unknown fields).

### 2.2 Block Mapping from Illustrative v3.1 Outline (§8.1) to BTC 1.2

| Illustrative §8.1 / §2.2 field | BTC 1.2 normative location | Notes |
|---|---|---|
| `schema_version: 3.1` | `contract.name` (`"build-task"`), `contract.version` (`"1.2"`) | Preserves BTC header block |
| `created_by`, `created_at` (§2.2) | `contract.created_by`, `contract.created_at` | Authenticated operator subject & UTC RFC 3339 timestamp |
| `task_id` | `task.task_id` | Also mirrored in `repository.branch` (`task/<task_id>`) and baseline record |
| `repository_id` (§2.2, §8.1) | `repository.repository_id` (plus `repository.repository` `<owner>/<name>`) | `repository_id` is the immutable provider identity (e.g., `github:123456789`); `repository` is the slug |
| `base_sha` (§2.2, §8.1) | `repository.base_sha` | Replaces BTC 1.1 `base_revision` in `1.2` contracts; 40-hex (or 64-hex) lowercase Git commit SHA |
| `delivery.mode` (illustrative `"unified_diff_v1"`) | `delivery.mode: "pull_request"` + `delivery.transport.allowed: ["unified_diff_v1"]` | Resolves §8.1 vs `build-branch-v3-specification-extension-git-patch-delivery.md` §4.1: `mode` is PR vs outputs-only; `transport` is how changes arrive |
| `delivery.deliverables_schema` | `delivery.deliverables_schema` | Optional for `unified_diff_v1`; MUST be present if a structured deliverable transport is ever enabled |
| `delivery.reports_schema` | `delivery.reports_schema` (`"exit-report/v1"`) | Mandatory for every enabled mode/transport (§8.2) |
| `dependencies.*` | `dependencies.requires`, `dependencies.blocks` (optional) | `requires` mandatory (may be `[]`); `blocks` optional pending `V31-OI-11` |
| `budgets.*` | `budgets.*` | All 12 positive-integer budgets (§3.3) |
| `context.self_contained` | `context.self_contained` + `dossier.categories.context` | Validator-derived; `contract.yaml` value cannot override Freeze Gate F6 |
| `acceptance.*` | `acceptance.checkable_invariants`, `acceptance.criteria`, `acceptance.target_paths` | `acceptance.criteria` MUST match `task.success_criteria` |
| Dossier layout & empty-dir rules (§3.4) | `dossier.namespace` + `dossier.categories.*` | Explicit category applicability declarations replace empty-directory inference |

### 2.3 Delivery Mode and Transport Restriction in POC v3.1

Per §1 and §5.2 of the remediation addendum:

- `delivery.mode` in BTC `1.2` MUST be `"pull_request"`.
- `delivery.transport.allowed`, `preferred`, and `fallback_order` MUST allow only `["unified_diff_v1"]` in this baseline.
- `structured_text_v1` MUST remain disabled in v3.1 dossier contracts until a normative structured manifest schema and path-mapping rule set are approved.
- `workspace_edit_v1` is deferred and MUST be rejected at schema validation time.
- `git_push` is not permitted in v3.1 POC contracts (agents write only via scoped response mechanisms defined in Phase 2).

### 2.4 YAML Authoring vs. Canonical JSON Hashing & Digest Compatibility

1. **Authoring / Git-tree files:** `.build-branch/dossier/contract.yaml`, `.build-branch/dossier/context/MANIFEST.yaml`, and `.build-branch/response/reports/exit.yaml` MAY be committed in YAML syntax or JSON syntax (since JSON is a valid subset of YAML 1.2).
2. **Hashed representation:** Hashing MUST ALWAYS operate over **canonical JSON UTF-8 bytes**, NEVER over raw YAML text.
   - `contract_sha = SHA-256(canonical_json(parsed_contract))`
   - `dossier_manifest_sha = SHA-256(canonical_json(parsed_manifest))`
3. **Digest compatibility with BTC 1.1:**
   - The canonical JSON encoding rules (§4.2) are identical to `BuildTaskContract.canonicalJson()` and `Json.write()` in `bbranch`.
   - BTC `1.1` contracts produce the exact same bytes and `contract_sha` digests as before.
   - BTC `1.2` contracts use the exact same canonicalization and SHA-256 function (`sha256Hex`).
   - Note on optional absent fields in BTC `1.2`: unlike BTC `1.1` `Deliverable.toJson()` (which serialized absent `media_type`/`encoding`/`max_bytes` as `""`/`0`), BTC `1.2` canonical JSON MUST omit absent optional fields completely and MUST NOT emit synthetic `""`, `0`, or `null` placeholders.

---

## 3. Normative Identifier Syntax (`V31-OI-02`)

All identifiers MUST be ASCII-only (unless explicitly noted), bounded in length, free of control characters and path separators, and MUST match the normative regexes below.

| Identifier | Scope of uniqueness | Normative regex / format | Max length | Example |
|---|---|---|---|---|
| `task_id` | Global within repository / store | `^task-[a-z0-9]{10,32}$` | 37 | `task-k9m2p4q7x1` |
| `execution_id` | Legacy BTC 1.1 / initial execution | `^exec-[a-z0-9]{10,32}$` | 37 | `exec-a1b2c3d4e5` |
| `response_id` | Unique within `task_id` | `^resp-[0-9]{4}-[a-z0-9]{8,16}$` | 26 | `resp-0001-7f3a9c2e` |
| `assignment_id` | Unique within `task_id` | `^asgn-[a-z0-9]{10,32}$` | 37 | `asgn-8d4e2f1a9c` |
| `agent_id` | Configured agent/adapter ID | `^[a-z0-9][a-z0-9._-]{1,62}[a-z0-9]$` | 64 | `claude-code-cli` |
| `scopedItemId` (`inputs[].id`, `entries[].id`, `checkable_invariants[].id`) | Unique within containing array | `^[a-z0-9][a-z0-9._-]{1,62}[a-z0-9]$` | 64 | `ctx-001`, `inv-ktlint-1` |
| `subjectId` (`created_by`, `operator_subject`) | Provider-qualified identity | `^[a-z][a-z0-9-]{1,31}:[A-Za-z0-9._:@-]{1,128}$` | 160 | `github:9876543:octocat` |
| `repository` | Provider repository slug | `^[A-Za-z0-9][A-Za-z0-9._-]{0,99}/[A-Za-z0-9._-]{1,100}$` (no `.`, `..`, or `.git` suffix) | 201 | `inscope-xlabs/gitana` |
| `repository_id` | Canonical immutable repo ID | `^github:[1-9][0-9]{0,19}$` | 32 | `github:813161304` |
| Trusted record IDs (`validation_record_id`, `sign_off_id`, `transfer_record_id`, `delivery_record_id`, `credential_id`) | Unique within trusted store | `^(val\|sgn\|xfr\|dlv\|cred)-[a-z0-9]{10,32}$` | 37 | `sgn-4b8e1c9d0a` |
| `gitSha` (`base_sha`, `issue_base_sha`, commit SHAs) | Git object ID | `^[0-9a-f]{40}([0-9a-f]{24})?$` | 64 | 40-char (SHA-1) or 64-char (SHA-256) lowercase hex |
| `sha256` (content/contract/manifest digests) | Cryptographic digest | `^[0-9a-f]{64}$` | 64 | 64-char lowercase hex |
| `utcTimestamp` | Point in time | `^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z$` | 30 | `2026-12-07T17:00:00Z` |
| `mediaType` | RFC 6838 MIME type | `^[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+$` | 128 | `text/x-kotlin` |
| Task branch | Per task | `^task/task-[a-z0-9]{10,32}$` | 255 | `task/task-k9m2p4q7x1` |
| Response branch | Per response | `^response/task-[a-z0-9]{10,32}/resp-[0-9]{4}-[a-z0-9]{8,16}$` | 255 | `response/task-k9m2p4q7x1/resp-0001-7f3a9c2e` |
| Delivery branch | Per task | `^delivery/task-[a-z0-9]{10,32}$` | 255 | `delivery/task-k9m2p4q7x1` |
| Context external `uri` | External reference | `^https://[^\s\u0000-\u001F\u007F]+$` (no userinfo, no fragment-only, no private/loopback IP literals) | 2048 | `https://example.invalid/spec` |

### 3.1 Timestamp Rules

- Timestamps MUST use UTC RFC 3339 format ending in `Z` (uppercase).
- Non-UTC offsets (`+00:00`, `-08:00`) MUST be rejected at validation boundaries.
- Calendar dates and times MUST be valid (e.g., month `01..12`, valid day for month/leap year, hour `00..23`, minute `00..59`, second `00..59`).

---

## 4. Serialization, YAML Parsing, and Canonicalization Rules (`V31-OI-02`)

### 4.1 Safe YAML Authoring Profile

Whenever a YAML file (`contract.yaml`, `MANIFEST.yaml`, `exit.yaml`) is parsed:

1. **Encoding:** Input bytes MUST be valid UTF-8 with NO Byte Order Mark (BOM `EF BB BF`). Invalid UTF-8 or unpaired surrogates MUST be rejected.
2. **YAML Version & Schema:** Parsers MUST use **YAML 1.2 Core Schema (JSON-compatible subset)**.
   - Unquoted `yes`, `no`, `on`, `off`, `y`, `n` MUST NOT coerce to booleans; only `true` and `false` are booleans.
   - Sexagesimals (`12:30`) MUST NOT coerce to integers.
3. **Forbidden YAML features (fail closed):**
   - Duplicate mapping keys at any nesting depth MUST be rejected.
   - Anchors (`&`) and aliases (`*`) MUST be rejected.
   - Merge keys (`<<`) MUST be rejected.
   - Custom or non-core tags (`!tag`, `!!binary`, `!!timestamp`, language-specific tags) MUST be rejected.
   - Multi-document streams (more than one document separated by `---`) MUST be rejected.
   - Explicit `null` (`null`, `~`, empty scalar value for non-string fields) MUST be rejected unless a schema explicitly permits null (none of the Phase 0 schemas permit `null`).
4. **Whitespace & line endings:**
   - Comments (`# ...`) and YAML formatting whitespace are ignored during parsing and are excluded from canonical bytes.
   - Line endings inside parsed multi-line string values MUST be normalized to LF (`\n`) or rejected if raw CR (`\r`) appears; trailing whitespace in YAML source lines outside block scalars is ignored, while string scalar content is preserved verbatim without silent trimming.

### 4.2 Canonical JSON Serialization (Normative Hashed Form)

Every digest (`contract_sha`, `dossier_manifest_sha`) MUST be computed over the exact UTF-8 byte output of the canonical JSON writer, conforming to `bbranch`'s `Json.write()` specification:

1. **Encoding:** UTF-8, no BOM, no trailing newline.
2. **Whitespace:** Zero insignificant whitespace outside string literals (`{`, `}`, `[`, `]`, `:`, `,` have no surrounding spaces or newlines).
3. **Object key ordering:** Keys of every JSON object MUST be sorted in strictly ascending **Unicode code point order** (identical to lexicographical UTF-8 byte order and identical to UTF-16 code unit order for all BMP characters). Absent optional fields MUST be omitted; `null` values MUST NOT be emitted.
4. **Array ordering:** Array element order is preserved as validated (no implicit reordering).
5. **Strings:** Enclosed in `"`. Escaping rules:
   - `"` → `\"`
   - `\` → `\\`
   - LF (`U+000A`) → `\n`
   - CR (`U+000D`) → `\r`
   - TAB (`U+0009`) → `\t`
   - Other control characters (`< U+0020`) → `\u00xx` (lowercase hex)
   - Forward slash `/` MUST NOT be escaped (`\/` is forbidden in canonical output).
   - Non-ASCII valid UTF-8 characters are emitted directly as UTF-8 bytes (not `\uXXXX` escaped).
6. **Numbers:** All numeric fields in Phase 0 schemas are integers. Rendered in minimal base-10 ASCII form: no leading `+`, no leading zeros (except `"0"`), no fractional `.0`, no exponent notation.
7. **Booleans:** Exactly `true` or `false`.
8. **Round-trip invariant:** `canonicalJson(parse(canonicalJson(x))) == canonicalJson(x)` MUST hold byte-for-byte.
9. **Digest calculation:** `SHA-256(canonical_json_bytes)` formatted as 64 lowercase ASCII hexadecimal characters (`[0-9a-f]{64}`).

### 4.3 Deterministic Handoff Canonicalization

For `.build-branch/dossier/handoff/<agent-assignment-id>.md` and `.sha256` (used in Phase 1 Freeze Gate F9):

1. UTF-8 without BOM.
2. LF (`\n`) line endings only (no `\r\n`).
3. No trailing spaces/tabs on any line; file ends with exactly one trailing `\n`.
4. `.sha256` stores `<64-hex-sha256>  <agent-assignment-id>.md\n` (or exact lowercase 64-hex digest verified against the exact UTF-8 bytes of `<agent-assignment-id>.md`).

### 4.4 Path Normalization and Security Rules

Matching and extending `PathPolicy.kt`:

1. **Repository-relative POSIX paths only:** Forward slash `/` separator only. Backslash `\` MUST be rejected in canonical contracts, manifests, patches, and reports (never silently treated as valid inside a frozen artifact).
2. **Length and depth limits:** Maximum 512 characters (and max 1024 UTF-8 bytes), max 64 path segments, max 255 UTF-8 bytes per segment.
3. **Rejected forms (fail closed):**
   - Empty or whitespace-only paths.
   - Leading `/` (absolute paths).
   - `..` or `.` segments anywhere in the path.
   - Empty segments (`//`).
   - NUL bytes (`\u0000`), C0 (`< 0x20`), DEL (`0x7F`), C1 control characters (`U+0080..U+009F`), `U+2028`, `U+2029`.
   - Drive letters or Windows stream syntax (`:`).
   - Percent-encoded characters (`%`).
   - Non-NFC Unicode strings (`Normalizer.Form.NFC(path) != path` MUST be rejected rather than silently re-encoded).
   - Trailing `/` on any field typed as a file path (trailing `/` is allowed only on directory roots in `policy.approved_write_paths`, `policy.denied_paths`, and `acceptance.target_paths`).
4. **Case-insensitive collision detection:** Duplicate detection across deliverables, manifest file paths, and effective patch target paths MUST compare `canonical(path).lowercase(Locale.ROOT)`.
5. **Directory containment:** Checking whether a file path lies inside an approved or denied directory root MUST compare **normalized path segments** (not raw string prefix): `docs-evil/a.md` is NOT inside `docs/`.
6. **Symlinks and submodules:** Git tree modes `120000` (symlink) and `160000` (submodule/gitlink) MUST be rejected by default. If a symlink is ever inspected in a worktree or archive, its target MUST resolve inside the designated root (`dossier/` or repository root) and any escaping symlink MUST be rejected.

---

## 5. Budgets, Units, and Cross-Field Validation Rules

### 5.1 Budget Units and Enforcing Gates (§3.3)

All 12 fields in `budgets` MUST be integers `>= 1`. Declared sizes in manifests are never trusted; validators MUST measure actual octet lengths of stored files and rendered handoff bytes/tokens.

| Field | Unit | Measurement rule | Enforcing gate |
|---|---|---|---|
| `dossier_bytes_total` | Raw bytes | Sum of raw byte sizes of all tracked files under `.build-branch/dossier/` (including `contract.yaml`, `spec/`, `invariants/`, `instructions/`, `policy/`, `context/`, `handoff/`) | F4 |
| `spec_bytes` | Raw bytes | Sum of raw byte sizes of files under `.build-branch/dossier/spec/` | F4 |
| `instructions_bytes` | Raw bytes | Sum of raw byte sizes of files under `.build-branch/dossier/instructions/` | F4 |
| `policy_bytes` | Raw bytes | Sum of raw byte sizes of files under `.build-branch/dossier/policy/` | F4 |
| `invariants_bytes` | Raw bytes | Sum of raw byte sizes of files under `.build-branch/dossier/invariants/` | F4 |
| `context_bytes_total` | Raw bytes | Sum of raw byte sizes of `MANIFEST.yaml` and all captured files under `.build-branch/dossier/context/` | F4 |
| `context_entry_bytes_max` | Raw bytes | Maximum raw byte size of any single captured file under `.build-branch/dossier/context/files/` | F4 |
| `context_entries_max` | Integer count | Maximum number of entries in `MANIFEST.yaml` (`entries.length`) | F4 |
| `handoff_tokens` | Tokens | Rendered token count of `<agent-assignment-id>.md` using the pinned deterministic token counter (`V31-OI-06`) | F4 |
| `handoff_bytes_max` | Raw UTF-8 bytes | Exact UTF-8 byte length of rendered `<agent-assignment-id>.md` | F4 |
| `report_bytes_max` | Raw bytes | Maximum raw byte size of `.build-branch/response/reports/exit.yaml` (and total `reports/` bytes) | R10 |
| `deliverables_bytes` | Raw bytes | Maximum sum of raw byte sizes of all files under `.build-branch/response/deliverables/` | R10 |

*(Default numeric limits and the normative token-counter specification remain tracked by `V31-OI-06`, which blocks Phase 1.)*

### 5.2 Normative Cross-Field Rules (Contract)

Because JSON Schema Draft 2020-12 does not express cross-property arithmetic or set containment across distinct properties, the validator MUST enforce all of the following rules in addition to schema validation:

1. **Branch binding:** `repository.branch` MUST equal `"task/" + task.task_id`.
2. **Denied-paths baseline:** `policy.denied_paths` MUST contain all four mandatory protected prefixes: `".git/"`, `".github/workflows/"`, `".bbranch/"`, and `".build-branch/"`.
3. **Deliverable path authorization:** Every `delivery.required_artifacts[i].path` MUST:
   - pass §4.4 path validation,
   - be unique under case-insensitive comparison (`lowercase`),
   - NOT match any entry in `policy.denied_paths`, and
   - lie within at least one entry of `policy.approved_write_paths` (segment-based containment).
4. **Acceptance target path consistency:** Every path in `acceptance.target_paths` MUST lie within `policy.approved_write_paths` and MUST NOT match `policy.denied_paths`.
5. **Criteria synchronization:** `acceptance.criteria` MUST equal `task.success_criteria` (same elements in the same order).
6. **Budget consistency:**
   - `budgets.context_entry_bytes_max <= budgets.context_bytes_total`
   - Each of `spec_bytes`, `instructions_bytes`, `policy_bytes`, `invariants_bytes`, `context_bytes_total`, `handoff_bytes_max` MUST be `<= budgets.dossier_bytes_total`
   - `budgets.deliverables_bytes <= delivery.limits.max_total_bytes`
   - `delivery.limits.max_patch_bytes <= budgets.deliverables_bytes`
   - Every `delivery.required_artifacts[i].max_bytes` (when present) MUST be `<= budgets.deliverables_bytes`
   - The sum of `delivery.required_artifacts[i].max_bytes` (for entries where set) MUST be `<= delivery.limits.max_total_bytes`.
7. **Dependency self-reference & overlap:**
   - `task.task_id` MUST NOT appear in `dependencies.requires` or `dependencies.blocks`.
   - `dependencies.requires` and `dependencies.blocks` (if present) MUST be disjoint.
8. **Supersession consistency:** If either `contract.supersedes_task_id` or `contract.supersedes_contract_sha` is present, BOTH MUST be present and `contract.supersedes_task_id != task.task_id`.
9. **Dossier category & invariant alignment:**
   - Every `acceptance.checkable_invariants[i].path` MUST be listed in `dossier.categories.invariants_checkable.files`.
   - If `acceptance.checkable_invariants` is non-empty, `dossier.categories.invariants_checkable.status` MUST be `"applicable"`.
   - Every `inputs[i].path` MUST appear as a `"captured"` `"file"` entry in `MANIFEST.yaml` with matching `sha256` (`digest`), and `dossier.categories.context.status` MUST be `"applicable"`.
   - All file paths across `dossier.categories.*` MUST have no case-insensitive duplicates and MUST reside in their respective category subdirectory (`spec/`, `invariants/checkable/`, `invariants/prose/`, `instructions/`, `policy/`).

---

## 6. Dossier Category Absence & Context Self-Containment Rules

### 6.1 Category Status Semantics (§3.4)

Empty Git directories carry no semantics. Applicability is declared in `dossier.categories`:

| Status | Meaning | Schema / Freeze Gate F3 behavior |
|---|---|---|
| `"applicable"` | Category is used by this task | `files` MUST contain `>= 1` entry (or `MANIFEST.yaml` MUST contain `>= 1` entry for `context`). Freeze fails if zero files exist on disk. |
| `"not_applicable"` | Category does not apply | `files` MUST be omitted/empty. `spec` and `invariants_prose` MAY be `"not_applicable"`. `instructions` and `policy` MUST ALWAYS be `"applicable"`. |
| `"explicitly_empty"` | Category explicitly has zero items | Permitted ONLY for `invariants_checkable` and `context`. If `context` is `"explicitly_empty"`, `MANIFEST.yaml` MUST have `entries: []`. |

### 6.2 Context Resolution & `self_contained` Derivation (§9)

For `.build-branch/dossier/context/MANIFEST.yaml` (`context-manifest-v1.schema.json`):

1. **Entry IDs & Paths:** All `entries[i].id` MUST be unique. All `path` / `captured_path` values MUST be unique (case-insensitive) and reside strictly under `.build-branch/dossier/context/files/`.
2. **Resolution states:**
   - `captured`: File MUST exist in `.build-branch/dossier/context/files/`, actual raw byte count MUST equal `size_bytes`, and actual SHA-256 MUST equal `sha256`. External `ref` captures MUST also record `uri` and `resolved_at`.
   - `unstable`: External source is intentionally uncaptured (`required` may be `true` or `false`, `rationale` mandatory).
   - `unresolved`: Reference could not be retrieved/verified. Freeze Gate F6 MUST fail if `required == true`.
   - `not_required`: Informational only; `required` MUST be `false` and `rationale` mandatory.
3. **Derived `self_contained` rule:**
   - The validator computes `derived_self_contained = entries.all { !it.required || it.resolution == "captured" }` (with every captured file present and hash-verified).
   - Note: If `context` is `not_applicable` or `explicitly_empty` (zero entries), `derived_self_contained` is `true` only if no external required context was omitted.
   - If any entry has `required == true` and `resolution == "unstable"`, `derived_self_contained` is `false`.
   - If `contract.context.self_contained` is authored as `true` while `derived_self_contained == false`, Freeze Gate F6 MUST fail closed.

---

## 7. Task Creation & Baseline Record (§2.2)

At task creation and freeze, the trusted system records an immutable baseline record conforming to [`schemas/task-baseline-record-v1.schema.json`](schemas/task-baseline-record-v1.schema.json):

- `task_id`: Unique `task-*` identifier.
- `repository_id`: Canonical `github:<numeric-id>` repository identity (plus `repository` slug).
- `base_sha`: Full immutable commit SHA on which the task is based.
- `contract_schema_version`: `"1.2"`.
- `contract_sha`: Lowercase 64-hex SHA-256 of canonical JSON of the frozen contract.
- `dossier_manifest_sha`: Lowercase 64-hex SHA-256 of canonical JSON of `MANIFEST.yaml` (if `context` is `not_applicable`, computed over `{"entries":[],"manifest_version":1}`).
- `created_by`: Authenticated operator or authorized system `subjectId`.
- `created_at`: UTC RFC 3339 timestamp.
- `state`: Lifecycle state starting at `"draft"`, transitioning irreversibly to `"frozen"` at Freeze Gate F2 (with `frozen_at` and `dossier_tree_sha` recorded).

`contract_sha` and `dossier_manifest_sha` are recorded in this external/trusted baseline record rather than inside `contract.yaml` itself, avoiding self-referential hash cycles.

---

## 8. Phase 0 Exit Criteria Verification

| Criterion (§2.4 & §14) | Phase 0 Design Status | Notes |
|---|---|---|
| Task repository (`repository_id`, `repository`) and `base_sha` unambiguously specified | Complete | Defined in `btc-1.2-v3.1.schema.json` and `task-baseline-record-v1.schema.json` |
| Contract schema and canonicalization rules versioned | Complete | `btc-1.2-v3.1.schema.json` (`1.2`), `context-manifest-v1.schema.json`, `exit-report-v1.schema.json`, §4 of this spec |
| Deterministic computation & verification of contract and manifest hashes defined | Complete | Canonical JSON UTF-8 + SHA-256 (`V31-OI-01`, §4.2) |
| No credentials/secrets permitted in contract, dossier, or handoff | Complete | Enforced by strict schemas (`additionalProperties: false`), HTTPS-only no-userinfo URIs, and Freeze Gate F10 |
| `V31-OI-01` and `V31-OI-02` closed | Complete | Recorded in `poc-v3.1-remediation-addendum.md` §18 |
