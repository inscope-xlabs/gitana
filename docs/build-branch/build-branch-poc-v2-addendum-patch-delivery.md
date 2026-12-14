# Build Branch --- POC v2 Addendum: Patch-Based Delivery

> **Closed plan (D-08, 2026-12-13).** Do not start work from this document. The only implementation pathway is the
> [Build Branch unified pilot](../../bbranch/docs/pilot/README.md). Open items: [plan closure](../../bbranch/docs/pilot/plan-closure.md).
> Kept for reference.

**Hosting application:** `inscope-xlabs/gitana`\
**Android application module:** `:app`\
**Package root:** `com.inscopexlabs.gitana.bbranch`\
**Source root:** `app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/`\
**Base documents:** Build Branch Minimum End-to-End POC Plan; Build
Branch POC Addendum Plan (revision 2); Build Branch System Architecture
& Functional Specification v3.0\
**BTC baseline:** 1.1, additive\
**Delivery mode:** `outputs_only` (unchanged)\
**New delivery transport:** `unified_diff_v1`\
**Status:** Proposed POC v2 addendum; implementation plan, not evidence
of implementation

------------------------------------------------------------------------

## 1. Purpose

This addendum extends the existing Build Branch POC addendum with a
third practical delivery path: an agent can return a unified diff patch
instead of pushing files to GitHub or formatting the result as a
structured text envelope.

The target agent may have:

-   no `git` executable;
-   no shell or command execution;
-   no `curl` or unrestricted network access;
-   no write-enabled GitHub credential;
-   read-only access to GitHub through an approved connector or browser;
-   the ability to inspect repository files and produce text.

The agent produces a patch. Build Branch receives it, validates it
against the approved task contract and the exact repository baseline,
stages the proposed changes, and---only after successful validation and
operator authorization---writes the result to the task branch.

**The central rule remains unchanged: Gitana owns repository writes.** A
patch is untrusted proposed change data, not an instruction to execute
and not permission to write.

This is an additive extension. It does not replace the current
structured-text envelope path or the direct Git push path.

## 2. Outcome and scope

After this addendum, the operator can select or accept one of the
following delivery transports, subject to the declared agent
capabilities:

  ----------------------------------------------------------------------------
  Transport              Agent capability  How the result    Who writes to the
                                           arrives           task branch
  ---------------------- ----------------- ----------------- -----------------
  `git_push`             Tier A: can use   Agent commits and Agent, subject to
                         Git and push      pushes changes    the existing Tier
                                                             A policy and
                                                             effective-diff
                                                             validation

  `structured_text_v1`   Tier C: text-only Agent returns a   Gitana
                                           structured text   
                                           envelope          

  `unified_diff_v1`      Tier C:           Agent returns one Gitana
                         text-only, but    multi-file        
                         able to produce a unified diff      
                         unified diff      patch             
  ----------------------------------------------------------------------------

A Tier C agent may be offered both `structured_text_v1` and
`unified_diff_v1`. The operator may choose the preferred transport, or
the task may define an allowed list and fallback order. The UI must
explain the difference in plain language.

### Included

1.  Add `unified_diff_v1` as an additive BTC 1.1 transport identifier.
2.  Generate task-specific patch instructions from the approved
    contract.
3.  Accept a patch by paste, Android file picker, or Android
    share-target.
4.  Parse standard multi-file unified diff text.
5.  Support additions, modifications, and deletions of regular text
    files.
6.  Validate paths, baseline, patch structure, hunk applicability, file
    sizes, and policy.
7.  Show a reviewable per-file change summary and text diff preview.
8.  Apply all accepted changes to a staged snapshot before any branch
    mutation.
9.  Commit the accepted patch set as one repository commit through
    GitHub's Git data APIs (or an equivalent provider operation).
10. Verify the resulting commit and branch reference before reporting
    success.
11. Record patch metadata, validation results, commit identity, and
    operator authorization in the task record.
12. Add focused unit and repository integration tests.

### Excluded

-   Running shell commands, `git`, patch executables, scripts, hooks, or
    agent-supplied code as part of patch intake.
-   Binary patch application or binary file replacement.
-   Git format-patch email-series parsing as a required POC capability.
-   Three-way merge, fuzzy application, automatic conflict resolution,
    or silently rebasing a patch.
-   Applying patches to arbitrary branches or repositories outside the
    approved task.
-   Applying changes to the base branch.
-   Pull-request creation, merging, or automated dispatch.
-   Treating an agent's claimed test results as verified test results.
-   Claiming that a Git branch is a runtime sandbox.
-   Supporting multiple concurrent patch submissions against the same
    task execution.

## 3. Relationship to the existing POC addendum

The current POC addendum already separates the delivery mode from the
transport:

-   `delivery.mode` remains `outputs_only`.
-   `delivery.transport` identifies how the deliverable bytes arrive.
-   `delivery.required_artifacts` defines what must be delivered.
-   `policy.approved_write_paths` and `policy.denied_paths` govern where
    changes may be written.

This addendum adds one transport value. It does not introduce a parallel
delivery model or weaken existing controls.

### 3.1 BTC 1.1 mapping

Illustrative contract fragment:

``` yaml
contract:
  version: "1.1"

delivery:
  mode: outputs_only
  transport:
    allowed:
      - structured_text_v1
      - unified_diff_v1
    preferred: unified_diff_v1
    fallback_order:
      - unified_diff_v1
      - structured_text_v1
  required_artifacts:
    - path: "app/src/main/kotlin/example/Feature.kt"
      media_type: "text/x-kotlin"
      required: true
      max_bytes: 65536
  limits:
    max_total_bytes: 10485760
    max_patch_bytes: 2097152
    max_patch_files: 40
  archive_before_cleanup: true
```

The fragment is illustrative. The implementation must map it onto the
existing BTC `delivery` block and the current `TaskContract` /
`GeneralTaskContract` model where practical. Do not create a second
general-purpose task contract.

### 3.2 Compatibility

-   Existing BTC 1.1 tasks that do not declare `unified_diff_v1` retain
    their current behavior.
-   A task may not submit a transport that is absent from its approved
    `delivery.transport.allowed` list.
-   The approved contract remains immutable after publish/provisioning.
-   Adding this transport does not authorize paths outside the approved
    write policy.
-   Unknown security-critical fields continue to fail closed.
-   The BTC version is not bumped solely for this additive POC transport
    if the v3 schema owner confirms it fits the existing 1.1 extension
    rules. Any incompatible schema change requires a separately approved
    version decision.

## 4. Patch input contract

### 4.1 Required POC format

The POC accepts **standard unified diff** text containing one or more
file sections. It must support the common form:

``` diff
--- a/path/to/existing-file.txt
+++ b/path/to/existing-file.txt
@@ -1,2 +1,2 @@
-old text
+new text
```

File additions use `/dev/null` as the old path; file deletions use
`/dev/null` as the new path.

The POC must not require `diff --git` headers. If such headers are
present, the parser may accept them as supplementary metadata, but the
`---` / `+++` file headers and hunk data remain authoritative for this
POC.

The POC must reject unsupported or ambiguous constructs rather than
guessing.

### 4.2 Supported change types

  -----------------------------------------------------------------------
  Change                              POC v2
  ----------------------------------- -----------------------------------
  Add regular UTF-8 text file         Supported

  Modify regular UTF-8 text file      Supported

  Delete regular text file            Supported, if the task policy
                                      permits deletion

  Multiple files in one patch         Supported

  Multiple hunks in one file          Supported

  Rename represented as delete plus   Supported only when both paths
  add                                 independently pass policy and the
                                      resulting operation is unambiguous

  Binary patch / binary file change   Rejected

  Symlink or submodule change         Rejected

  File mode or executable-bit change  Rejected

  Git metadata, index, or commit      Rejected or ignored only where
  metadata directives                 explicitly specified as
                                      non-operative metadata; never
                                      executed

  Git format-patch email series       Not required; reject with a clear
                                      unsupported-format result
  -----------------------------------------------------------------------

### 4.3 Patch metadata recorded by Gitana

The agent does not get to establish the authoritative baseline or
policy. Gitana associates each submission with the currently selected
task and records:

-   `patch_set_id`;
-   `task_id`;
-   `execution_id`;
-   `attempt`;
-   approved contract digest;
-   repository identity;
-   task branch;
-   expected base revision (commit SHA);
-   received timestamp;
-   input method (`paste`, `file_picker`, or `share_target`);
-   patch format (`unified_diff_v1`);
-   byte length;
-   SHA-256 digest of the exact received patch bytes;
-   parser version;
-   derived changed-path list;
-   validation outcome;
-   eventual commit SHA, if committed;
-   operator authorization event.

All metadata is created or verified by Gitana. Agent-supplied claims are
retained only as untrusted annotations.

## 5. Agent prompt and capability declaration

When `unified_diff_v1` is selected, the task-specific prompt must tell
the agent:

1.  Inspect the exact task branch and base revision identified in the
    contract.
2.  Use only the read-only repository access made available to it.
3.  Do not attempt to push, commit, modify the repository, or request
    broader credentials.
4.  Produce one standard unified diff containing every intended file
    change.
5.  Use repository-relative paths with `a/` and `b/` prefixes for
    existing files.
6.  Use `/dev/null` for the absent side of additions and deletions.
7.  Include sufficient context lines for exact application.
8.  Do not include binary changes, symlinks, submodules, mode changes,
    scripts, hooks, or executable instructions.
9.  Do not change files outside the approved deliverables and approved
    write paths.
10. Return the complete patch without truncation and state whether it is
    complete.
11. Report tests actually performed separately from tests not performed.
    Do not claim Gitana has verified them.

The prompt must include the task ID, execution ID, branch, base commit
SHA, contract digest, declared deliverables, path policy summary, size
limits, and the expected patch format.

The prompt is guidance, not enforcement. Gitana independently derives
changed paths from the parsed patch and validates every change.

## 6. Patch admission and application pipeline

Patch handling is divided into two phases. **Admission must not mutate
the task branch.**

### 6.1 Phase A --- Patch Set Admission

1.  **Receive.** Read the pasted or selected file as data. Enforce a
    byte limit before parsing.
2.  **Bind to task.** Associate the submission with the active
    task/execution. Reject if there is no eligible task or if the task
    does not allow `unified_diff_v1`.
3.  **Digest.** Compute SHA-256 over the exact received bytes and store
    the digest.
4.  **Baseline check.** Confirm the task branch still points to the
    expected baseline commit. If it has advanced, reject as stale; do
    not silently rebase.
5.  **Parse.** Parse every file header and hunk. Reject malformed,
    truncated, unsupported, or ambiguous patch syntax.
6.  **Canonicalize.** Canonicalize every path using the same
    `PathPolicy` used by contract publication and envelope intake.
7.  **Authorize paths.** Every changed path must be within
    `policy.approved_write_paths`, must not match `policy.denied_paths`,
    and must be compatible with the declared deliverables. A patch must
    not widen policy.
8.  **Check file operations.** Verify additions, modifications, and
    deletions against the base tree. Reject unexpected missing files,
    duplicate/conflicting file sections, and unsupported file types.
9.  **Apply in memory.** Apply hunks to base file contents with exact
    context matching and zero fuzz. No repository mutation occurs.
10. **Validate result.** Check UTF-8 validity, per-file and total byte
    limits, required artifact coverage, and applicable pinned
    validators.
11. **Build preview.** Show files added, modified, and deleted; old/new
    sizes; validation outcomes; and a diff preview.
12. **Await authorization.** Require explicit operator confirmation
    before proceeding to the application phase.

Any failure produces a stable machine-readable rejection code and safe
explanation. No failure may partially update the task branch.

### 6.2 Phase B --- Patch Set Application

1.  Reconfirm task identity, contract digest, branch identity, and
    expected branch head.
2.  Construct the complete resulting tree from the validated staged
    snapshot.
3.  Create the required Git blobs and one tree/commit using GitHub's Git
    database APIs or an equivalent repository-provider operation.
4.  Create a commit whose parent is the exact expected baseline commit.
5.  Update the task branch reference without force. If the branch has
    moved, the update must fail and the submission must be reported as
    stale/conflicted.
6.  Read back the branch and commit; verify the branch points to the new
    commit and that its tree matches the staged result.
7.  Record the commit SHA, patch digest, changed paths, validation
    evidence, operator authorization, and operation ID.
8.  Update delivery state only after repository verification succeeds.

**Atomicity requirement:** all accepted file changes from one patch
submission must become visible through one branch-reference update to
one commit. Do not write files one by one through separate Contents API
commits. If the provider cannot offer the required
single-commit/reference-update behavior, the implementation must not
claim atomic patch application.

The app may create unreferenced blobs, trees, or commits during a failed
attempt. These are not considered delivered because the task branch
reference has not been moved. Record the failure and allow provider
garbage collection; do not attempt destructive cleanup of unrelated
objects.

## 7. Baseline, conflicts, and concurrency

-   The expected baseline is the immutable commit SHA recorded for the
    task execution, not a moving branch name.
-   Patch application uses exact context matching. Fuzzy matching and
    automatic three-way merge are out of scope.
-   A patch that does not apply cleanly is rejected with file and hunk
    context.
-   A patch generated against a different baseline is rejected.
-   If the branch changes between admission and application, recheck the
    branch head and abort.
-   The branch reference update must be non-force and must fail if it
    cannot safely advance from the expected parent.
-   A retry must use the same idempotency key to discover whether the
    prior operation committed successfully before attempting another
    commit.
-   A new patch submission after a rejection receives a new patch-set
    identity; it does not overwrite the rejected submission or its audit
    evidence.
-   Do not auto-rebase, auto-merge, or silently regenerate patch hunks.

## 8. Policy and security requirements

1.  Treat patch bytes, file names, hunk content, comments, and metadata
    as untrusted input.
2.  Never execute patch content, scripts, hooks, shell commands, or
    repository-provided tooling during intake.
3.  Apply the same canonical path rules as the BTC and structured-text
    pipeline: separator normalization; absolute and parent traversal
    rejection; Unicode NFC policy; case-insensitive duplicate detection;
    symlink and submodule rejection; fail-closed handling of ambiguous
    paths.
4.  Validate both old and new paths for modifications, deletions, and
    rename-like changes.
5.  Reject paths in denied locations even if an approved root also
    appears to include them.
6.  Enforce declared deliverables, approved write paths, per-file
    limits, total limits, patch byte limit, and maximum changed-file
    count.
7.  Do not trust patch headers to identify the true baseline or
    authorize writes.
8.  Do not allow the patch to modify the task contract, policy,
    protected enforcement files, input attachments, `.git/`,
    `.github/workflows/`, or `.bbranch/` internals unless a separately
    approved policy explicitly permits a narrowly defined case. The POC
    default denies them.
9.  Do not persist or expose the GitHub token in the prompt, patch, task
    files, audit record, or logs.
10. Keep the app's repository write credential separate from the agent's
    read-only connector credential. The agent credential is not used to
    commit the patch.
11. Require operator preview and confirmation before the first branch
    mutation.
12. Do not delete the task branch until the resulting artifacts are
    archived and verified under the existing POC cleanup rules.

The POC's in-app validation is not equivalent to protected CI
enforcement or a trusted backend. The runbook and UI must state that
limitation.

## 9. State and audit integration

Patch intake must use the existing independent execution, delivery, and
repository state dimensions.

Suggested delivery states:

``` text
not_received
  -> patch_received
  -> patch_admission
  -> patch_rejected
  -> patch_ready_for_review
  -> patch_authorized
  -> patch_applying
  -> patch_committed
  -> artifacts_verified
```

These are delivery sub-states, not replacements for the broader
execution or repository state machines.

A rejected patch leaves the execution in a report/validation-failed
condition; it must not be represented as completed. A successful commit
is not by itself proof that all task success criteria are satisfied.
Existing artifact validation, archive verification, operator
confirmation, and cleanup gates remain in force.

Audit events must identify at least:

-   patch received;
-   patch digest computed;
-   baseline accepted/rejected;
-   parser result;
-   path-policy result;
-   validation result;
-   preview presented;
-   operator authorization or rejection;
-   commit creation;
-   branch-reference update;
-   post-write verification;
-   failure/retry/reconciliation.

Never record secrets or unnecessary patch contents in ordinary logs. The
exact patch may be retained in the task's controlled delivery record
subject to the existing retention policy.

## 10. User experience

The task setup wizard should present a plain-language choice:

-   **Agent can push to GitHub** --- direct Git delivery.
-   **Agent can return text** --- structured text envelope.
-   **Agent can return a patch** --- Gitana applies a reviewed patch.

If the operator chooses "Not sure", allow the configured safe fallback
order. Do not select a transport that the contract does not allow.

The patch intake screen should show:

-   task and execution identity;
-   repository and task branch;
-   expected base commit (short SHA);
-   patch file name or paste source;
-   received byte count and digest;
-   parse status;
-   changed-file summary;
-   additions/modifications/deletions;
-   policy and validator results;
-   preview;
-   explicit **Apply patch to task branch** confirmation.

The button must remain disabled until admission succeeds. The UI must
distinguish **Received**, **Validated**, **Authorized**, **Committed**,
and **Verified**.

## 11. Implementation layout

Keep all Android implementation code under the existing app source root:

``` text
app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/
├── delivery/
│   ├── patch/
│   │   ├── UnifiedDiffParser.kt
│   │   ├── PatchSet.kt
│   │   ├── PatchAdmissionService.kt
│   │   ├── PatchApplicationService.kt
│   │   ├── PatchPreview.kt
│   │   └── PatchResult.kt
│   └── (existing envelope delivery files)
├── github/
│   └── (existing repository-provider client; extend through its interface)
├── contract/
│   └── (existing BTC 1.1 and PathPolicy)
└── state/
    └── (existing operation journal and state model)
```

This is a logical suggestion, not a requirement to create empty
abstractions. Reuse the existing repository adapter, `PathPolicy`,
validator registry, task record, and operation journal. Do not introduce
a second patch-specific policy engine or a second task model.

Tests belong under:

``` text
app/src/test/kotlin/com/inscopexlabs/gitana/bbranch/delivery/patch/
```

## 12. Acceptance criteria

The POC v2 patch path is accepted only when all of the following are
demonstrated:

### Format and parser

1.  Parse a standard unified diff with multiple file sections.
2.  Parse multiple hunks in one file.
3.  Accept additions, modifications, and permitted deletions.
4.  Reject malformed, truncated, binary, mode-change, symlink,
    submodule, and unsupported Git-format-patch input with clear codes.
5.  Reject duplicate or conflicting file sections.
6.  Preserve exact UTF-8 text and newline behavior according to a
    documented parser policy.

### Policy and baseline

7.  Reject absolute paths, traversal, ambiguous Unicode paths,
    case-colliding paths, denied paths, and paths outside approved
    roots.
8.  Reject any patch whose old/new paths do not satisfy policy.
9.  Reject a stale baseline.
10. Reject hunks that do not apply with exact context.
11. Enforce per-file, total-byte, patch-byte, and changed-file limits.
12. Confirm the contract digest and task identity before application.

### Atomic application and recovery

13. Apply a multi-file patch as one commit and one branch-reference
    update.
14. Verify the resulting branch head and tree.
15. Simulate a branch-head race and prove that no force update or
    partial delivery occurs.
16. Retry after an ambiguous network result without creating duplicate
    commits.
17. Prove that parser, validation, preview, and operator-cancel failures
    do not mutate the task branch.

### Product flow

18. A Tier C agent with read-only repository access can inspect the task
    and return a patch without `git`, shell, `curl`, or write-enabled
    GitHub access.
19. The operator can paste or select the patch in Gitana, review the
    derived file list, and authorize application.
20. A successful patch follows the existing artifact manifest, archive
    verification, and cleanup gates.
21. The UI distinguishes agent-reported claims from Gitana-verified
    facts.

## 13. Reference patch fixture and diagnostic findings

The previously reviewed `bb-feature-upgrade-1.txt` submission is a
useful **multi-file unified-diff diagnostic fixture**. It contains
additions and modifications across Kotlin source, XML resources, and
tests. It demonstrates why the intake path must handle more than a
single output file.

It must not be treated as a passing fixture without correction and
review:

1.  **Path-root mismatch:** the patch paths use a `bbranch/src/...`
    layout, while the current Build Branch README identifies the Android
    module as `:app` and the source root as
    `app/src/main/kotlin/com/inscopexlabs/gitana/bbranch/`. The patch
    must be reconciled with the actual repository tree and task-approved
    paths. The parser must not guess a path prefix or silently rewrite
    paths.
2.  **In-memory history test defect:** the fixture uses a constant clock
    value while expecting different timestamps. The test data or clock
    must be corrected.
3.  **File-store test root defect:** the fixture reloads the file store
    from a different root directory than the one used for the write. The
    test must use the same root.
4.  **Persistence robustness review:** the proposed file store silently
    treats read/parse errors as an empty history and writes directly
    rather than atomically. These are code-review findings, not generic
    patch-parser errors; they require explicit review and tests.

Expected behavior: the patch is received and parsed, but admission
rejects any paths that do not match the actual approved repository
paths. The parser must not "fix" the patch by inventing a source-root
mapping. After the author corrects the paths and tests, the same fixture
can be used for a positive multi-file acceptance run.

## 14. Delivery plan and implementation order

  -----------------------------------------------------------------------
  Order                   Work                    Observable result
  ----------------------- ----------------------- -----------------------
  1                       Extend BTC 1.1          `unified_diff_v1` is
                          transport enum and      accepted only when
                          contract validation     declared

  2                       Build unified-diff      Multi-file patch parses
                          parser and parser tests without repository
                                                  writes

  3                       Integrate existing      Invalid paths and
                          `PathPolicy` and        content are rejected
                          validator registry      

  4                       Implement baseline      Preview is derived from
                          fetch and in-memory     exact base commit
                          patch application       

  5                       Build patch review UI   Operator sees and
                          and operator            authorizes the exact
                          confirmation            change set

  6                       Implement Git           All accepted changes
                          tree/commit/ref update  appear in one verified
                          path                    commit

  7                       Add idempotency,        No duplicate or partial
                          stale-head, failure,    branch delivery
                          and recovery tests      

  8                       Integrate artifact      Patch path completes
                          manifest, archive,      the existing POC
                          cleanup, runbook        lifecycle
  -----------------------------------------------------------------------

## 15. Definition of success

The POC v2 patch extension succeeds when a text-only agent with
read-only repository access can inspect a task's pinned source, return a
multi-file unified diff without Git or shell access, and have Gitana
safely validate, preview, authorize, apply, commit, and verify the
complete change set as one repository update---without changing the
approved contract, bypassing policy, or granting the agent write
credentials.

**Proof path:**

`Android task setup → pinned task branch → read-only agent inspection → unified diff response → Gitana admission and preview → operator authorization → one verified branch commit → artifact/archive checks → explicit cleanup`

------------------------------------------------------------------------

**End of POC v2 addendum**
