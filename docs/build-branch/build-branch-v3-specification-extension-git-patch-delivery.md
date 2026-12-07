# Build Branch --- v3 Specification Extension: Git Patch Delivery

**Parent specification:** Build Branch --- System Architecture &
Functional Specification v3.0\
**Proposed extension:** Git Patch Delivery\
**Contract integration:** Build Task Contract (`BTC`)\
**Proposed transport identifier:** `unified_diff_v1`\
**Status:** Proposed normative extension; requires schema-owner review
and incorporation into the next approved v3 revision

------------------------------------------------------------------------

## 1. Purpose and scope

This document defines Git patch delivery as a first-class delivery
transport within Build Branch. It extends the v3 specification without
changing the product definition, core architecture, task lifecycle, or
delivery modes.

Patch delivery allows an agent to produce repository changes as patch
data even when the agent cannot push to GitHub, run Git, execute shell
commands, or access the repository through a write-enabled credential.
Build Branch receives the patch, validates it against the approved Build
Task Contract (BTC), applies it to the pinned workspace state, and
controls repository publication.

The patch is an untrusted representation of proposed file changes. It is
not executable code, not an authority-bearing instruction, and not
permission to modify any repository path.

### 1.1 Design objectives

The extension MUST:

1.  Preserve agent and provider neutrality.
2.  Keep the BTC as the authoritative task and policy contract.
3.  Separate delivery mode from delivery transport.
4.  Support agents with read-only repository access.
5.  Bind every patch set to an immutable task, execution, contract
    digest, repository, branch, and base revision.
6.  Validate the effective changed paths and resulting content against
    trusted policy.
7.  Prevent partial multi-file delivery.
8.  Require explicit authorization for consequential repository
    mutation.
9.  Preserve idempotency, auditability, artifact verification, and safe
    cleanup.
10. Distinguish agent-reported claims from facts verified by Build
    Branch or a trusted provider.

### 1.2 Non-goals

This extension does not define:

-   a general-purpose patch execution environment;
-   arbitrary command execution or patch hooks;
-   a replacement for Git or repository-provider APIs;
-   automatic conflict resolution or fuzzy patch application;
-   a runtime sandbox;
-   automatic merging or PR approval;
-   a guarantee that patched source code is correct or secure;
-   a requirement that the Android application host an agent;
-   a new delivery mode parallel to `outputs_only` or `pull_request`.

## 2. Terminology

  -----------------------------------------------------------------------
  Term                                Definition
  ----------------------------------- -----------------------------------
  Patch                               A serialized description of file
                                      changes, expressed in a supported
                                      patch format

  Patch Set                           One or more ordered patches
                                      submitted as one logical delivery
                                      attempt

  Patch Manifest                      Trusted metadata binding a patch
                                      set to task, execution, contract,
                                      repository, baseline, format, and
                                      digests

  Patch Admission                     Parse, bind, authenticate context,
                                      validate, and stage a patch set
                                      without changing the task branch

  Patch Application                   Materialize an admitted patch set
                                      in an isolated staged workspace

  Patch Publication                   Make the validated result visible
                                      on the approved repository branch
                                      through an atomic commit/reference
                                      update

  Baseline                            The immutable commit SHA against
                                      which the patch set is intended to
                                      apply

  Effective Diff                      The actual resulting tree
                                      difference between the baseline and
                                      staged result, independently
                                      derived by Build Branch

  Patch Report                        Structured outcome of admission,
                                      application, publication, and
                                      post-publication verification
  -----------------------------------------------------------------------

Agent-supplied patch metadata is untrusted. The authoritative manifest
is created or verified by Build Branch.

## 3. Architecture and responsibility boundaries

Patch delivery uses existing v3 logical components. It does not
introduce a seventh top-level component.

### 3.1 Build Branch Interface

The interface MUST provide:

-   transport selection or capability-informed transport recommendation;
-   patch paste/file intake;
-   patch receipt status;
-   per-file preview and validation results;
-   explicit operator authorization;
-   publication and verification status;
-   safe error and recovery presentation.

The interface MUST NOT implement path enforcement, patch parsing policy,
or repository mutation directly.

### 3.2 Task Contract Engine

The engine MUST:

-   validate that the approved contract permits the selected patch
    transport;
-   bind the patch set to the approved contract digest;
-   provide the authoritative deliverable and policy constraints;
-   reject unsupported transport or contract versions;
-   preserve contract immutability.

### 3.3 Execution Manager

The manager MUST coordinate patch admission, application, publication,
retries, timeouts, idempotency, reconciliation, and state transitions.
It MUST persist enough non-secret operation metadata to recover from
process death or ambiguous provider responses.

### 3.4 Agent Execution Interface

The AEI MUST be able to describe an agent's ability to produce supported
patch text independently of its ability to execute Git or write to a
repository. An adapter MAY deliver the patch as text, a file, or another
explicitly supported payload transport.

Provider-specific patch acquisition MUST remain behind the adapter
boundary. The core BTC MUST NOT contain provider-specific credentials or
protocol details.

### 3.5 Repository and Delivery Manager

The manager MUST:

-   resolve the exact baseline tree;
-   stage and apply the patch set;
-   derive the effective diff;
-   publish the resulting tree as one logical repository update;
-   verify the resulting commit and branch reference;
-   produce artifact and patch reports;
-   preserve archive-before-cleanup behavior.

### 3.6 Enforcement and Trust Layer

The enforcement layer MUST independently validate trusted policy and
authorization. It MUST NOT rely on agent-authored instructions, patch
metadata, mutable repository task files, or Android UI behavior as the
sole security control.

## 4. Build Task Contract extension

### 4.1 Transport field

The existing BTC `delivery.mode` field continues to identify the
delivery mode. Patch delivery is a transport value under
`delivery.transport`.

The following identifier is defined:

-   `unified_diff_v1` --- a standard unified diff payload containing one
    or more file sections.

The following remains unchanged:

-   `delivery.mode: outputs_only` means deliver required artifacts
    without requiring a PR.
-   `delivery.mode: pull_request` means deliver through the PR
    lifecycle.
-   `delivery.transport` identifies how proposed bytes or changes are
    received.

The transport MUST NOT be confused with the delivery mode.

### 4.2 Illustrative BTC fragment

``` yaml
contract:
  name: build-task
  version: "1.1"

delivery:
  mode: outputs_only
  transport:
    allowed:
      - git_push
      - structured_text_v1
      - unified_diff_v1
    preferred: unified_diff_v1
    fallback_order:
      - unified_diff_v1
      - structured_text_v1
  required_artifacts:
    - path: "src/feature/Feature.kt"
      media_type: "text/x-kotlin"
      required: true
      max_bytes: 65536
  limits:
    max_patch_bytes: 2097152
    max_patch_files: 100
    max_total_bytes: 10485760
  archive_before_cleanup: true
```

This is illustrative. The normative schema MUST define field types,
defaults, bounds, and compatibility behavior before implementation.

### 4.3 Proposed transport constraints

The BTC schema SHOULD support:

  ---------------------------------------------------------------------------
  Field                                   Meaning
  --------------------------------------- -----------------------------------
  `delivery.transport.allowed[]`          Explicitly permitted transports

  `delivery.transport.preferred`          Preferred permitted transport

  `delivery.transport.fallback_order[]`   Ordered alternatives, each of which
                                          must also be allowed

  `delivery.limits.max_patch_bytes`       Maximum encoded patch-set payload
                                          size

  `delivery.limits.max_patch_files`       Maximum distinct changed paths

  `delivery.limits.max_total_bytes`       Maximum total resulting content
                                          size or the existing total artifact
                                          cap, as precisely defined by schema
  ---------------------------------------------------------------------------

A task MUST be rejected if preferred/fallback values are not members of
the allowed list, if limits are invalid, or if the selected transport is
not allowed.

The schema owner MUST resolve whether `max_total_bytes` is a limit on
delivered artifact bytes or on all resulting changed-file bytes. The
implementation MUST use one documented interpretation consistently.

### 4.4 Compatibility and versioning

-   Existing contracts without `unified_diff_v1` retain existing
    behavior.
-   Existing BTC 1.1 contracts MUST NOT be interpreted as permitting
    patch delivery unless the transport is explicitly declared or a
    formally approved compatibility rule says otherwise.
-   Unknown security-critical fields MUST fail closed.
-   Unsupported major contract versions MUST be rejected before patch
    admission.
-   A minor version may add the transport and optional limit fields only
    if the schema compatibility policy permits it.
-   If the addition changes required semantics or breaks existing
    consumers, the BTC version MUST be advanced according to the
    versioning policy rather than silently extending 1.1.

## 5. Patch formats and payload model

### 5.1 Required format: `unified_diff_v1`

The required interoperable format is standard unified diff text with
file headers and hunks. The format MUST support multiple file sections
and multiple hunks per file.

The parser MUST support the standard old/new file path convention,
including `/dev/null` for additions and deletions.

The format does not require Git-specific `diff --git` headers. If such
headers occur, they are supplementary and MUST NOT override validated
file paths derived from the unified diff file headers.

### 5.2 Optional future format

A future extension MAY define `git_format_patch_v1` for Git format-patch
email-series payloads. It is not required by this extension's baseline
conformance profile. Implementations MUST NOT claim support unless they
parse and validate the format, message boundaries, patch ordering, and
metadata according to a separately defined profile.

### 5.3 Baseline payload model

A patch set is associated with a trusted manifest. The patch bytes
themselves may be delivered as one file or as an ordered list of patch
payloads.

Illustrative manifest:

``` yaml
patch_set:
  schema: "patch-set/v1"
  patch_set_id: "UUID"
  task_id: "UUID"
  execution_id: "UUID"
  attempt: 1
  contract_digest: "sha256:..."
  repository:
    provider: github
    repository_id: "provider-specific-id"
    branch: "build/task-id-example"
    base_revision: "commit-sha"
  format: unified_diff_v1
  patches:
    - patch_id: "UUID"
      sequence: 1
      sha256: "..."
      size_bytes: 12345
```

This manifest is illustrative. Build Branch MUST generate or verify
authoritative values from its trusted task record and exact received
bytes. An agent MUST NOT be allowed to choose the repository, branch,
base revision, policy, or contract digest that Build Branch will trust.

### 5.4 Multiple patches and ordering

A patch set MAY contain multiple patch payloads. Each patch MUST have a
unique identifier and explicit sequence number. The sequence MUST be
contiguous and deterministic.

Patches are applied in sequence to a staged workspace:

-   Patch 1 is applied to the exact baseline.
-   Patch N is applied to the result of Patch N-1.
-   All patches are validated and published as one logical patch set.
-   The patch set is rejected if any patch fails.

A patch set MUST NOT be partially published. The implementation MUST
define a maximum patch count and total payload limit.

## 6. Binding, identity, and integrity

Every patch set MUST be bound to:

-   `task_id`;
-   `execution_id`;
-   `attempt`;
-   approved contract digest;
-   repository identity;
-   approved task branch;
-   immutable base revision;
-   patch format;
-   ordered patch identifiers;
-   exact payload byte lengths and SHA-256 digests.

Build Branch MUST calculate digests over the exact received bytes before
normalization or parsing. If transport decoding is required, the
implementation MUST define whether the digest applies to the encoded
payload, decoded patch bytes, or both.

A patch set submitted for a different task, execution, contract
revision, repository, branch, or baseline MUST be rejected.

The manifest and payload MUST be retained or referenced according to the
task's retention policy. Secrets MUST NOT be included.

## 7. Patch admission

Patch admission MUST be a non-mutating operation with respect to the
task branch.

The admission pipeline MUST:

1.  Enforce transport, payload, patch-count, and byte limits.
2.  Bind the submission to the active task and execution.
3.  Verify the approved contract digest.
4.  Confirm the repository and task branch identity.
5.  Confirm that the expected baseline is still applicable.
6.  Parse the complete patch set.
7.  Validate format, sequence, file headers, and hunk structure.
8.  Canonicalize all old and new paths.
9.  Validate all paths against approved write paths, denied paths,
    deliverables, and protected actions.
10. Validate file existence and operation semantics against the baseline
    tree.
11. Apply hunks to a staged representation with exact context matching.
12. Validate resulting content and file sizes.
13. Derive the effective diff independently.
14. Produce a patch report and review preview.
15. Await required authorization before publication.

Admission MUST fail closed on malformed, truncated, ambiguous,
unsupported, or incomplete input.

## 8. Patch application and publication

### 8.1 Staged application

Patch application MUST occur in an isolated staged workspace or
equivalent immutable in-memory/tree representation. The staged result
MUST NOT become visible on the task branch until every patch and policy
check has passed.

The application engine MUST:

-   apply patches in the declared order;
-   use deterministic path and text encoding rules;
-   require exact hunk context unless a separately approved matching
    policy is defined;
-   reject unresolved conflicts;
-   reject partial application;
-   calculate the complete resulting tree;
-   derive the effective diff from baseline to staged result.

Fuzzy matching, implicit offset guessing, and automatic three-way merge
MUST NOT be used unless a future specification defines their safety,
determinism, and operator-consent semantics.

### 8.2 Atomic publication

The complete patch set MUST be published as one logical repository
update.

For GitHub, an implementation may create blobs, a tree, and a commit
through the Git database API, then update the approved branch reference.
Equivalent providers MUST provide a comparable atomic publication
boundary.

The commit MUST have the exact approved baseline as its parent unless a
separately approved concurrency/rebase policy is specified.

The branch reference update MUST NOT force-push. Before publication,
Build Branch MUST re-read and compare the current branch head with the
expected baseline. If it has moved, publication MUST abort and enter
reconciliation/conflict handling.

The implementation MUST verify after publication:

-   the branch reference points to the expected new commit;
-   the new commit has the expected parent;
-   the resulting tree matches the staged tree;
-   the effective changed paths remain within approved policy;
-   the publication operation is recorded.

If these conditions cannot be verified, delivery MUST NOT be marked
successful.

### 8.3 Provider limitations

If a repository provider cannot publish the entire change set
atomically, the implementation MUST either use a provider-supported
transaction equivalent or reject patch publication for that provider. It
MUST NOT silently fall back to sequential file writes while claiming
atomicity.

## 9. Path and content policy

Patch delivery MUST reuse the BTC path policy and the same
canonicalization implementation used by other delivery transports.

At minimum, policy MUST define:

-   separator normalization;
-   absolute path rejection;
-   parent traversal rejection;
-   Unicode normalization;
-   case-sensitivity and duplicate detection;
-   encoded and unusual path handling;
-   symlink handling;
-   submodule and nested repository handling;
-   additions, modifications, deletions, and rename-like changes;
-   file mode changes;
-   protected paths and repository metadata.

All old and new paths MUST be validated. A rename-like change MUST be
treated as a deletion and an addition for policy purposes unless a
stricter explicit rename rule exists.

The effective diff MUST be checked against trusted policy, not merely
against the path list asserted by the agent or declared in patch
headers.

### 9.1 Protected paths

The default policy SHOULD deny patch modifications to:

-   `.git/`;
-   protected CI and workflow definitions;
-   Build Branch task-contract and policy copies;
-   `.bbranch/` control metadata;
-   input attachment locations;
-   credential, secret, and enforcement configuration paths.

The exact denylist MUST be derived from the task's trusted policy and
repository configuration. A patch MUST NOT change the policy that
authorizes that same patch.

### 9.2 Supported file types

The baseline profile SHOULD support regular UTF-8 text files only.
Binary patching, symlinks, submodules, executable mode changes, and
special file types MUST be rejected unless a later profile defines their
handling and security requirements.

## 10. Authorization and trust

A valid patch is not automatically authorized for publication.

The authorization policy MUST define:

-   which actor may authorize publication;
-   whether operator confirmation is mandatory;
-   whether additional policy or trusted checks are required;
-   whether the authorization is bound to the exact patch digest and
    staged tree digest;
-   how authorization expires or is invalidated if the task, baseline,
    or patch changes.

For operator-mediated delivery, confirmation MUST be bound to the exact
previewed patch set. Any change to the payload, baseline, contract
digest, or staged result invalidates the prior confirmation.

The agent's identity and statements remain reported evidence unless
independently authenticated. A patch must not be treated as proof that
the agent ran tests or complied with instructions.

The agent's read-only repository credential MUST remain separate from
Build Branch's repository write authority. Build Branch MUST NOT pass
its write credential to the agent.

## 11. State model and reporting

Patch-specific delivery states SHOULD include:

``` text
not_received
  -> received
  -> admission_pending
  -> rejected
  -> admitted
  -> awaiting_authorization
  -> authorized
  -> applying
  -> publishing
  -> published
  -> verified
```

Failure and recovery states MUST be explicit, including:

-   malformed or unsupported patch;
-   policy rejection;
-   stale baseline;
-   hunk conflict;
-   content validation failure;
-   authorization denied or expired;
-   publication failure;
-   ambiguous provider response;
-   post-publication verification failure;
-   reconciliation required.

These are delivery states or substates. They MUST NOT collapse the
independent execution, delivery, and repository state dimensions defined
by v3.

A Patch Report MUST include:

-   patch-set identity;
-   task and execution identity;
-   contract digest;
-   repository and branch;
-   baseline and resulting commit;
-   format and payload digests;
-   changed-path summary;
-   additions, modifications, and deletions;
-   validation results;
-   authorization identity and timestamp;
-   publication and verification results;
-   stable error codes and correlation identifier.

## 12. Idempotency, concurrency, and recovery

Patch admission, application, and publication MUST be idempotent.

A stable operation identifier MUST bind at least the task, execution,
attempt, patch-set identity, and operation type.

On retry, the Execution Manager MUST first determine whether the
original operation completed. It MUST NOT create duplicate commits or
publish a second copy of the same patch set.

A branch-head change between admission and publication MUST trigger a
stale-baseline/conflict result. The implementation MUST NOT silently
rebase or apply to the new head.

If the provider response is ambiguous, Build Branch MUST reconcile the
branch reference and commit history before retrying.

If application or publication fails, the system MUST preserve the patch
report and relevant non-secret evidence. It MUST NOT mark delivery
complete or allow cleanup based on an unverified result.

## 13. Artifact manifest, archive, and cleanup

Patch publication does not remove existing artifact requirements.

Where patch delivery produces task deliverables, Build Branch MUST:

1.  Derive the resulting artifacts from the approved contract and
    effective tree.
2.  Validate paths, media types, sizes, and configured validators.
3.  Calculate digests.
4.  Create or update the artifact manifest.
5.  Archive the artifacts outside the disposable branch.
6.  Verify archived bytes against the manifest.
7.  Record archive success.
8.  Only then permit destructive branch cleanup under the existing
    authorization policy.

A published commit is not equivalent to a verified archive. Archive
failure MUST continue to block cleanup unless a separately approved
emergency policy applies.

## 14. Security considerations

Implementations MUST consider:

-   parser differential and malformed-input attacks;
-   path traversal and Unicode/case collisions;
-   oversized payloads and decompression/resource exhaustion;
-   duplicate/conflicting file sections;
-   malicious source content and prompt injection;
-   symlink and submodule escapes;
-   stale-baseline and branch-head race conditions;
-   unauthorized protected-path changes;
-   credential leakage;
-   partial publication and ambiguous network responses;
-   malicious or misleading test claims;
-   patch replay across tasks or contract revisions.

Patch parsing and validation MUST be deterministic and resource-bounded.
Patch content MUST never be executed during admission or application.
Security controls MUST be enforced by trusted code outside
agent-authored instructions.

## 15. Conformance and acceptance tests

A conforming implementation MUST test at least:

### Parsing

1.  Single-file modification.
2.  Multi-file patch with additions, modifications, and deletions.
3.  Multiple hunks per file.
4.  Ordered multi-patch set.
5.  Malformed and truncated patch.
6.  Binary patch rejection.
7.  Unsupported mode, symlink, submodule, and format rejection.
8.  Duplicate and conflicting file sections.

### Identity and policy

9.  Wrong task, execution, attempt, contract digest, repository, branch,
    or baseline.
10. Absolute path and parent traversal.
11. Unicode normalization ambiguity.
12. Case-insensitive duplicate path.
13. Approved/denied path overlap.
14. Protected policy or workflow modification.
15. Per-file, total-byte, patch-byte, and file-count limits.

### Application and publication

16. Exact-context success.
17. Context mismatch rejection without fuzzy application.
18. No branch mutation during admission or preview.
19. Atomic multi-file publication as one commit.
20. Branch-head race and stale baseline rejection.
21. No force-push.
22. Ambiguous response reconciliation without duplicate commit.
23. Post-publication tree and branch verification.

### Lifecycle and trust

24. Authorization bound to exact patch digest and staged tree.
25. Agent-reported tests distinguished from trusted test evidence.
26. Artifact manifest and archive integrity.
27. Cleanup blocked until archive verification.
28. Read-only agent credential separated from Build Branch write
    authority.
29. Process-death recovery during admission and publication.
30. Audit records contain no secrets.

## 16. Migration and compatibility

Implementations adding this extension MUST:

-   leave existing `git_push` and `structured_text_v1` tasks unchanged;
-   require explicit transport permission for patch submissions;
-   preserve existing `delivery.mode` semantics;
-   reuse existing BTC path policy and validator registry;
-   preserve contract immutability and digest rules;
-   preserve independent execution, delivery, and repository state;
-   preserve archive-before-cleanup;
-   record implementation support for `unified_diff_v1` in
    adapter/transport capability declarations.

No existing task should be silently migrated to patch transport.
Operators must approve any change to a task's allowed transport list
through a new approved contract revision or execution according to the
BTC change policy.

## 17. Implementation guidance and POC boundary

The POC may implement the GitHub provider path first, using the Git
database APIs to create a complete tree and commit and then advance the
task branch reference. This is a provider-specific implementation of the
general atomic-publication requirement, not a reason to leak GitHub API
types into the BTC or AEI.

The POC may restrict the format to regular UTF-8 text, a single
unified-diff payload per patch set, bounded file count and payload size,
and explicit operator authorization. These are implementation-profile
restrictions and MUST be documented as such.

The POC MUST NOT claim full v3 conformance merely because the patch
happy path works. Full conformance also requires the security,
idempotency, recovery, audit, archive, and acceptance requirements in
this extension and the parent v3 specification.

## 18. Decisions requiring schema-owner approval

Before this extension is merged into the normative v3 specification, the
schema owner MUST approve:

1.  Whether `unified_diff_v1` is added under BTC 1.1 or requires a
    minor/major schema revision.
2.  The exact schema and types for `delivery.transport` and
    patch-specific limits.
3.  Whether `max_total_bytes` measures artifact payloads, changed-file
    output bytes, or both through separate fields.
4.  Whether the authoritative patch manifest is persisted as a
    first-class BTC-adjacent object or an execution/delivery record.
5.  The baseline conformance profile for text encoding, line endings,
    path quoting, and hunk matching.
6.  The supported deletion and rename semantics.
7.  The provider-neutral atomic publication contract and GitHub adapter
    mapping.
8.  The authorization policy for operator-mediated publication.
9.  The retention policy for raw patch payloads and reports.
10. The future status, if any, of `git_format_patch_v1`.

------------------------------------------------------------------------

**End of v3 Git Patch Delivery extension**
