# Gitana Build Branch Execution Roles Specification v1.1

Dec 21, 2026 · @Douglas John

Version 1.1 replaces v1.0 after architecture review. It resolves the open decisions with proposed defaults, fixes the review findings and maps the design onto the Gitana app, relay and GitHub.

## Status, scope and changes from v1.0

**Status:** proposed baseline for implementation planning. Decisions marked *proposed default* are resolved here so engineering can start, and the operator confirms each one before release.

The terms MUST, SHOULD and MAY are normative. MUST and MUST NOT are mandatory. SHOULD and SHOULD NOT are strong recommendations that need documented justification to depart from. MAY is optional.

Execution Roles lets several agent roles contribute to one Build Branch task. One role, the Executor, may change the candidate. All other roles are advisory. The operator approves or rejects every role submission. The Execution Controller enforces the contract, the gates and the audit trail.

### What changed from v1.0

| v1.0 finding | v1.1 resolution | Section |
| --- | --- | --- |
| Advisors could only review work already accepted and locked | Advisors review pinned, validated but unapproved Executor work inside a review packet | 5 |
| No mapping to the real architecture | Controller in the Gitana app, relay as transport, GitHub refs and a separate agent identity as the enforcement boundary | 3, 7 |
| Protected paths listed only `.git/**` | Control paths are denied to every agent and checked on the commit diff | 7 |
| Single Executor not enforced | Contract validation requires exactly one Executor | 4 |
| Ungated stage acceptance and promotion undefined | Stages are validated, then locked when a gate or role approval covers them; the candidate advances only on approval | 5, 8 |
| Corrective-change mechanism contradicted revision-only rule | One mechanism: a contract revision that can import a locked prefix | 6 |
| Retention could delete approved artifacts | Approved artifacts are never deleted, only archived | 11 |
| Secret redaction conflicted with the immutable ledger | Payloads live outside the hash chain and are tombstoned | 10 |
| Delegates and parallel execution contradicted open items | Resolved: no delegates and sequential execution in v1 | 6, 12 |
| Gate precedence and state machines incomplete | New precedence table, Locked and Revising states | 5, 6, 9 |
| Ledger omitted notifications, user actions and UI | Full event catalogue, notifications and a ledger screen | 10 |
| AGENTS.md not tied to rulesets | Standard AGENTS.md generated at provisioning | 4 |

## Assumptions to confirm before implementation

The design depends on these assumptions about Gitana. If one is wrong, the named section needs rework.

| ID | Assumption | If wrong |
| --- | --- | --- |
| A1 | The Execution Controller runs inside the Gitana Android app and holds the controller GitHub credential in the Keystore. The Cloudflare relay is transport only and holds no authority. | Sections 3, 8 and 9 change; recovery must move to the relay. |
| A2 | Agents push to GitHub through a separate identity (bot account or GitHub App) that has no write access to candidate or control refs. | Enforcement becomes detective only; see section 7. |
| A3 | Repository rulesets or branch protection are available on the repository. | The operator is warned at provisioning, and diff validation and ref verification are the only barriers. |
| A4 | One operator approves everything. There are no delegates in v1. | Section 6 needs a delegation model. |
| A5 | One task has one active execution, one candidate branch and sequential role order. | Section 5 and the commit protocol need concurrency control. |
| A6 | The app stores state in a local transactional database such as SQLite or Room. | Section 8 needs a different durability mechanism. |
| A7 | Agent runtimes run outside the Controller and are untrusted. | Isolation requirements in section 7 tighten. |

## Principles, actors and architecture

### Principles

1. **Single candidate authority.** One authoritative candidate exists per task.
2. **One Executor.** Exactly one role per contract revision may change candidate content.
3. **Operator governance.** The operator approves or rejects every role submission and every gated stage.
4. **Controller authority.** The Execution Controller owns state, gates and transitions. It is infrastructure, not an agent.
5. **Contract-bound execution.** Every run is governed by a versioned, operator-confirmed contract.
6. **Atomic stages.** A stage produces a complete, validated result or no accepted change.
7. **Immutable history.** Decisions and approved submissions are append-only.
8. **Revision transparency.** A revision starts a new epoch and never rewrites earlier history.
9. **Least privilege.** Each role gets only the access its work needs.
10. **Enforcement over instruction.** No critical requirement depends on an agent following instructions or reporting its own compliance.
11. **Recoverability.** Persisted state is enough to reconcile after any interruption.

### Actors and components

| Actor | Authority |
| --- | --- |
| Operator | Confirms the contract, approves or rejects submissions, authorizes revisions, pauses and cancels |
| Execution Controller | Runs inside the Gitana app. Owns state, scheduling, gate evaluation, validation, promotion and recovery |
| Relay | Transports messages between the app and agent runtimes. Holds no workflow authority and no controller credential |
| Executor | Proposes candidate changes through staged commits on its run ref |
| Advisory role | Produces analysis, reviews and test evidence in its own artifact area |
| Agent identity | A GitHub identity used only by agents. It can write run refs and nothing else |
| GitHub repository | Stores refs and commits. It is the enforcement boundary for agent writes |

An agent’s statement that work is complete, passed or approved is never authoritative. The Controller decides from validated commits and persisted records.

### Repository ref layout

| Ref | Purpose | Who may update it |
| --- | --- | --- |
| `main` | Delivery target | Controller identity, only at final delivery |
| `bbranch/<task>/r<rev>/candidate` | Authoritative candidate | Controller identity, fast-forward only, only on approval |
| `bbranch/<task>/control` | Contract, rulesets, ledger checkpoints | Controller identity only |
| `bbranch/<task>/r<rev>/<role>/<run>` | One run of one role | Agent identity, create and update, one ref per run |

The repository rulesets restrict candidate and control refs to the Controller identity where the plan allows it. Whatever the rulesets do, the Controller verifies the real ref state and validates every commit diff before trusting a submission (section 7).

## Contract, roles and provisioning

### Execution contract

A contract is a versioned, immutable, operator-confirmed record for one revision. It holds the enabled roles, execution order, stage plan, gates and gating factors, write paths, ruleset identifiers and hashes, retry and timeout policy, and approval requirements.

### Activation checks

The Controller MUST refuse to activate a contract unless all of these hold:

- Exactly one role has the Executor class.
- The dependency graph is acyclic. In v1 the order is also a single linear sequence.
- Every role has declared read and write paths, and no advisory role may write candidate paths.
- The Executor’s allowed paths exclude every control path listed in section 7.
- Every stage has acceptance criteria, applicable gating factors and an approval flag.
- Every role’s ruleset is generated, hashed and shown to the operator.
- The operator has confirmed the complete setup.

### Role catalogue (decision O-01)

The first release ships five role templates: **Executor**, **Planner**, **Reviewer**, **Tester** and **Security Reviewer**. A contract uses any subset that includes the Executor. Documentation is not a separate role: documentation changes are Executor stages, and documentation review is a Reviewer task.

### Role definition fields

| Field | Requirement |
| --- | --- |
| Role ID, name, purpose | Stable identifier and a plain description |
| Class | `executor` or `advisory` |
| Input and output schemas | Versioned and machine-checkable |
| Permissions | Explicit allowed and denied capabilities |
| Write paths | Executor: allowed candidate paths. Advisory: its own artifact area only |
| Ruleset | Version, hash and location |
| Acceptance criteria | Machine-checked and operator-assessed |
| Dependencies | Required earlier roles or stages |
| Timeout and retry policy | See section 9 |

### Role inputs

Every run receives an input manifest that fixes its inputs by commit SHA or content hash. Inputs are in three classes:

| Class | Meaning |
| --- | --- |
| Accepted | Locked, approved output from earlier roles or stages |
| Pending | A validated but unapproved Executor submission, pinned by SHA and read-only. Used only inside a review packet (section 5) |
| Context | Task description, repository references and operator notes. Advisory, never authoritative |

### Role outputs

Every submission uses a versioned schema with task, revision, epoch, role, stage, run and submission IDs, the input manifest hash, outcome, summary, artifact references, candidate change reference (Executor only), validation evidence, declared and detected gating factors, limitations, and content hashes. A submission with missing fields, bad references or a schema mismatch is rejected as invalid before the operator sees it.

### Provisioning

1. The operator drafts the contract and selects gating factors.
2. The Controller generates each role’s ruleset and stage plan from fixed templates.
3. The operator reviews and confirms the full setup, including the hashes.
4. The Controller creates the candidate and control refs and commits the contract and rulesets to the control ref.
5. The Controller installs the standard `AGENTS.md` on the candidate branch.
6. The Controller records the provisioning events in the ledger and moves the task to READY.

### Standard AGENTS.md

The Controller generates one `AGENTS.md` per task from a fixed template. It states the role and contract revision, the ruleset path and hash, allowed and denied paths, the stage plan and current stage, how to register a submission (run ref name and manifest), and the prohibited actions. It also states that these instructions are not the enforcement mechanism. Any change to `AGENTS.md` by an agent fails validation.

## Stages, submissions and review packets

### Stage definition

Every role task is split into mandatory atomic stages. Each stage defines its objective, input manifest, permitted output paths, expected outputs, acceptance criteria, automated checks, gating factors, approval flag, and timeout and retry policy. Stages should be small enough that rejecting one does not repeat unrelated work.

### Stage states

`PENDING → READY → RUNNING → VALIDATING → VALIDATED`, then either `AWAITING_OPERATOR → LOCKED` or, for ungated stages, `VALIDATED → LOCKED` when a later gate or the role approval covers them.

Other states: `REJECTED`, `FAILED`, `TIMED_OUT`, `CANCELLED`, `ROLLED_BACK`, `BLOCKED` and `SUPERSEDED`. The Controller validates every transition and refuses illegal ones. `LOCKED` is a real state: a locked stage is approved and protected for the rest of the revision.

### Executor stage rules

1. Each stage is one commit on the Executor’s run ref. Stage commits form a linear chain starting at the tip of the candidate ref.
2. Validation runs on the immutable commit SHA, never on a live working directory.
3. An **ungated** stage that passes validation becomes `VALIDATED`. It stays on the run ref and does not move the candidate.
4. A **gated** stage becomes `AWAITING_OPERATOR`. On approval it locks that stage and every earlier validated stage in the run, and the candidate ref fast-forwards to that commit.
5. When the last stage is validated, the Controller registers the **role submission**. The operator always decides on it. Approval locks all remaining stages and advances the candidate.
6. The candidate ref only moves forward, and only on operator approval.

### Rejection and rerun

A rejection records a reason and names the stages to redo. The rerun starts a new run ref from the last locked commit and gets new run and submission identities. Rejected attempts are retained and never overwritten. A rerun cannot go behind a locked stage without a contract revision.

Rolling back an unapproved stage means discarding its run ref into quarantine. Locked stages are never rolled back. A defect in a locked stage requires a contract revision (section 6).

### Review packets

Advisory roles can only be useful before the Executor’s work is locked, so v1.1 adds the review packet.

1. The Executor’s work reaches a stage or submission that needs a decision. The Controller pins its commit SHA.
2. Advisory roles scheduled after the Executor receive the pinned SHA as a **Pending** input, read-only. Each submission records that SHA.
3. The operator decides on the whole packet: the Executor submission and the advisory submissions bound to that SHA.
4. **Approve:** the Executor work locks, and the attached advisory submissions are approved and locked with it.
5. **Reject the Executor submission:** the advisory submissions on that SHA become `SUPERSEDED`, not approved. The Executor reruns, and the advisors run again against the new SHA.
6. **Reject one advisory submission:** only that advisor reruns on the same SHA.
7. A **blocking review gate** hides the approve action until the required advisory submissions are registered. A non-blocking gate shows them if present and does not wait.

This keeps the rule that an approved submission is never run again: a superseded advisory submission was never approved, and a new run against a new SHA is a new run. Advisory roles that run before the Executor, such as the Planner, are approved on their own and locked.

Findings from an advisory role that runs only after the Executor’s work is locked cannot change that work except through a contract revision. Contracts should therefore schedule reviewers and testers inside review packets.

## Governance, gates and contract revisions

### Operator authority

In v1 a single authenticated operator approves, rejects, revises, pauses and cancels. There are no delegates. Each decision records the operator identity and authentication context, the decision, timestamp, target submission ID and commit SHA, contract revision and rationale. An approval always binds to one immutable submission and SHA, never to a role’s general status.

### Blocking and non-blocking gates

- A rejected **blocking** gate halts every dependent stage until a rerun is approved.
- A rejected **non-blocking** gate is logged and the flow continues, but only if no downstream stage needs its output and no mandatory policy requires a hold.
- In v1 the order is sequential, so a halt stops everything after the rejected role.

### Gating factors (decision O-02)

The Controller detects factors from evidence, not from the agent’s declaration. An agent’s declared factors can only add holds.

| Factor | Detection source | Tier |
| --- | --- | --- |
| `security` | Path classes for auth, token, Keystore, network config and manifest permissions, plus scanner results | Operator-selectable |
| `persistence` | Database schema, migrations, storage and preferences paths | Operator-selectable |
| `build-config` | Gradle, dependency and CI files | Operator-selectable |
| `scope-deviation` | Changed paths inside allowed paths but outside the declared stage scope | Operator-selectable, default blocking |
| `validation-failure` | Required automated check failed | Operator-selectable |
| `large-change` | Diff above a threshold (default 400 changed lines or 20 files) | Operator-selectable |
| `secret-detected` | Secret pattern found in a diff or artifact | Platform-mandatory |
| `control-path-write` | Any change to a protected control path | Platform-mandatory |
| `integrity-mismatch` | Ref, hash or ledger mismatch | Platform-mandatory |

Every gate result records the factors, the evidence and the policy version.

### Gate precedence

| Tier | Source | Rule |
| --- | --- | --- |
| 1 | Platform-mandatory restrictions | Cannot be weakened or overridden. The operator can only reject or revise the contract |
| 2 | Contract blocking gates | Set by the operator before provisioning |
| 3 | Role and stage gates | Set by the stage plan |
| 4 | Operator non-blocking gates | Informational |

A lower tier never weakens a higher tier. A path outside a role’s allowed paths is a rejection, not a gate.

### Contract revisions

Only the operator can start a revision. A revision:

- records the reason and creates a new immutable contract version and execution epoch (epoch number equals revision number);
- shows the full revised setup for confirmation and revalidates roles, order, gates, paths and rulesets;
- resets all roles to eligible, with exactly one Executor, who may differ from the previous revision;
- gives the new epoch its own candidate ref, `bbranch/<task>/r<rev>/candidate`, so no earlier candidate is ever rewritten;
- keeps every earlier submission, decision and ledger event, marked `SUPERSEDED` where applicable.

### Corrections to locked work (decisions O-07 and O-14)

There is one mechanism: a revision with an **import**. The operator may import a locked **prefix** of the previous epoch, meaning stages up to just before the defective one. Rules:

- Later stages depend on earlier ones, so only a prefix can be imported, never a gap.
- The new candidate ref starts at the last imported stage commit. Imported stages keep their original provenance and approval records and are marked `IMPORTED`.
- The Controller revalidates each imported stage: the commit must exist, match its recorded hash and still pass current mandatory policy.
- The defective stage and everything after it run again as new runs in the new epoch.
- Advisory submissions import only if their pinned SHA is inside the imported prefix and the operator selects them.
- The default is to import nothing.

## Isolation and security

Agent runtimes are untrusted, even when run locally. The design does not depend on sandboxing an agent. It relies on what the agent can reach through GitHub and on validation of what it submits.

### Enforcement layers (decision O-04)

| Layer | Mechanism | Type |
| --- | --- | --- |
| Identity | Agents use a separate GitHub identity with a token limited to the repository. They never receive the controller credential | Preventive |
| Repository rulesets | Candidate and control refs accept writes only from the Controller identity. Agent identity writes run refs only | Preventive, depends on assumption A3 |
| Ref verification | Before and after every run the Controller reads the candidate, control and `main` refs and compares them with the ledger. A mismatch quarantines the run and raises a security event | Detective |
| Diff validation | Every submission is validated on its immutable commit SHA before any promotion | Preventive for promotion |
| Hash checks | The Controller verifies ruleset, contract and `AGENTS.md` hashes against the control ref | Detective |
| Secret scanning | Diffs and artifacts are scanned before promotion | Preventive for promotion |

If the repository plan does not support rulesets, the operator is warned at provisioning that enforcement is detective only. Promotion is still protected, because nothing reaches the candidate without validation and operator approval.

### Protected control paths

The Executor and all advisory roles MUST NOT change any of these. They are denied by default and the denial wins over any allow pattern:

- `.git/**` at any depth, matched case-insensitively
- `AGENTS.md` and the `.bbranch/**` directory (contract mirror, rulesets, ledger checkpoints)
- `.github/**`, unless a stage explicitly allows it and is gated as `build-config`
- `.gitmodules`

### Path validation algorithm (decision O-03)

The Controller validates the Git tree diff between the base SHA and the submitted SHA. It never trusts live filesystem state, so symlink races and replacement races do not apply. For every changed entry (add, modify, delete, rename, mode change):

1. Reject non-UTF-8 paths, NUL or control characters, backslashes, absolute paths, empty segments, `.` or `..` segments, and segments ending in a dot or space.
2. Normalize to Unicode NFC. Reject two entries that differ only by case or normalization, and match protected paths with case folding.
3. Reject any segment equal to `.git` after case folding, including NTFS short-name forms such as `git~1`.
4. Reject symlinks (mode 120000) and submodule entries (mode 160000). Reject new executable bits unless the stage allows them.
5. Match the normalized path against the stage’s allowed and denied patterns. Denied wins.
6. Reject files over the size limit (default 5 MB) and binary additions unless the stage allows them.
7. Advisory run refs may only change files under `artifacts/<role>/<run>/`. Any other change is a rejection and a security event.

The role ID `candidate` is reserved so role refs cannot collide with the candidate ref.

### Forgery, replay and stale work

The Controller issues every run ID before a run starts and creates the submission record when it ingests a run ref. A push alone creates nothing. Pushes to refs from an old epoch, an unknown run ID or a finished run are quarantined and never change state.

### Secrets

The controller credential stays in the Android Keystore and never leaves the app. Prompts, rulesets, ledger entries and artifacts MUST NOT contain secrets. A detected secret is a mandatory hold: the artifact is not promoted, a security incident event is recorded, and the operator is told to rotate the affected token.

### Required security tests

- Advisory role attempts to change candidate content or refs
- Path traversal, case and Unicode tricks, symlink and submodule additions
- Writes to `.git`, `AGENTS.md`, `.bbranch` and workflow files
- Ruleset or contract tampering
- Forged, replayed and stale-epoch submissions
- Cross-task and cross-role access
- Secret leakage into prompts, logs and artifacts
- Unauthorized approval or revision attempts
- Direct pushes to the candidate or control refs by the agent identity

## Commit protocol and recovery (decision O-05)

### Promotion protocol

Promotion advances the candidate ref after an operator approval. It changes local state and a remote ref, so it is a two-step commit with a durable intent.

1. **Record intent.** In one local database transaction, store the operator decision, a `PROMOTE_INTENT` row (promotion ID, task, revision, `from_sha`, `to_sha`, decision ID) and the ledger events.
2. **Update the remote.** Read the candidate ref. It must equal `from_sha`. Update it to `to_sha` without force, so a non-fast-forward update fails.
3. **Confirm and commit.** Read the ref back. If it equals `to_sha`, run a second local transaction that marks the intent `COMMITTED`, sets the covered stages to `LOCKED`, and records the `PROMOTED` ledger event.
4. **Handle failure.** A network error leaves the intent open and the Controller retries with backoff. A ref that is neither `from_sha` nor `to_sha` is an integrity incident: the task becomes `BLOCKED` with a security event.

The intent is durable before the remote effect, and the remote ref is the source of truth for whether the effect happened. The promotion ID makes every step idempotent.

### Rollback

The candidate only moves forward on approval, so there is nothing to roll back on it. Rolling back unapproved work means moving its run ref into quarantine. If quarantine fails, the candidate is unaffected. The Controller records the failure and does not start another run for that role until it is cleared.

### Restart reconciliation

Before scheduling anything after an app, process or device restart, the Controller:

1. Loads the active contract and epoch and verifies the ledger hash chain.
2. Reads the candidate, control and `main` refs and compares them with the ledger.
3. Resolves every open intent. If the ref equals `to_sha`, it completes the second transaction. If it equals `from_sha`, it retries step 2. Any other value blocks the task.
4. Marks runs that were `RUNNING` as unknown, checks their run refs and provider status, and applies the timeout policy.
5. Restores pending approvals and holds.
6. Resumes only if every check passed. If authoritative state cannot be established, it holds in `BLOCKED` and never guesses.

### Idempotency and replay protection

Every command carries a unique command ID. Decisions are unique per submission. A repeated approval, promotion or ledger event is a no-op. A response from a timed-out, superseded or stale-epoch run is quarantined and cannot change state.

## Task lifecycle, retries and reliability

### Task states

`DRAFT → CONFIGURING → VALIDATING_CONTRACT → READY → RUNNING`

Other states: `AWAITING_OPERATOR`, `PAUSED`, `BLOCKED`, `RECOVERING`, `REVISING`, `COMPLETED`, `FAILED` and `CANCELLED`. Transitions are persisted and validated. The user interface derives status from persisted state, never from local assumptions.

### Timeouts and heartbeats

Every run has a timeout. Defaults, configurable per contract: 30 minutes per stage and 2 hours per role run. Activity on the run ref or the provider counts as a heartbeat. No activity for 10 minutes raises a stalled notification and does not fail the run. A timeout is never treated as success.

### Retry and escalation (decision O-06)

| Failure class | Automatic retry | Then |
| --- | --- | --- |
| Transport, relay or provider error | Up to 2 attempts, backoff 30 seconds then 2 minutes | Operator decides |
| Invalid output or schema failure | None | Operator reruns |
| Validation or policy failure | None | Operator reruns |
| Timeout | None | Operator decides |
| Operator rejection | Not automatic | Rerun by operator decision |

After 3 consecutive failed or rejected attempts at the same stage, the Controller stops and asks the operator to choose: revise the contract or stage plan, run one more attempt with an explicit acknowledgment, or cancel. The count is configurable per contract.

### Cancelling provider work (decision O-12)

Cancellation is best effort. The Controller records the run ref’s tip SHA at the moment of cancellation and ignores any later push or response from that run. Where rulesets allow, it also removes the agent identity’s write access to that run ref. A provider that cannot stop a run does not block the cancellation.

### Pause, cancel and unavailable operator

- **Pause** prevents new runs and preserves state. In-flight runs finish or are cancelled, as the operator chooses.
- **Cancel** stops new work, requests termination of active runs, and records any run that could not be stopped. Accepted history is never discarded.
- **Operator unavailable:** decisions stay pending and nothing is ever auto-approved. Reminders go out after 1 hour and 24 hours by default.

### Completion criteria

A task is `COMPLETED` only when:

- all required roles and stages are in acceptable terminal states and every blocking gate is resolved;
- every required operator approval is recorded;
- the final candidate passes the required validation;
- no open intent or reconciliation issue exists;
- the ledger chain and artifact lineage verify.

Unresolved non-blocking findings are allowed only if the contract permits it, and the final status reports them.

### Failure handling

| Failure | Required response |
| --- | --- |
| Invalid contract | Prevent activation with actionable errors |
| Invalid role output | Reject the submission and keep diagnostics |
| Advisory role changes candidate or refs | Quarantine the run and record a security event |
| Executor writes outside policy | Reject the submission and leave the candidate untouched |
| Gate detected | Hold according to tier and show the evidence |
| Blocking submission rejected | Halt dependent work |
| Non-blocking submission rejected | Continue only if dependency and mandatory policy checks allow it |
| Provider timeout | Mark timed out, keep diagnostics, apply retry policy |
| Duplicate or stale response | Quarantine with no state change |
| Crash during promotion | Resolve the open intent from the remote ref, never guess |
| Ref, hash or ledger mismatch | Block the task and start reconciliation |
| Operator unavailable | Keep pending and remind, never auto-approve |
| Contract revision | Start a new epoch after full confirmation |

## Audit ledger, notifications and operator screens

### What the ledger records

The ledger is a durable, task-based, append-only record of every stage, step, process, major event, state change, operator action and notification. Corrections are new events, never edits.

| Category | Examples |
| --- | --- |
| Contract | Draft, validation, confirmation, revision, import |
| Provisioning | Ref creation, ruleset generation, `AGENTS.md` install |
| Role run | Scheduled, started, heartbeat gap, finished, timed out, cancelled |
| Stage | Every state transition, validation results, lock |
| Submission and packet | Registered, pinned SHA, superseded, approved, rejected |
| Gate | Factors, evidence, policy version, hold, release |
| Operator action | Approve, reject, revise, pause, cancel, export |
| Promotion | Intent, remote update, committed, delivered |
| Security | Denied write, secret detected, integrity mismatch, quarantine |
| Recovery | Reconciliation started, intent resolved, blocked |
| Notification | Sent, delivered, acknowledged |

Operator actions that change state, and every export, are recorded. Opening a screen is not.

### Event envelope

Each event carries an event ID, sequence number, task ID, contract revision and epoch, role, stage, run and submission IDs where they apply, event type and outcome, actor (operator, Controller or agent identity), timestamp, input and output content references, commit SHA where applicable, ruleset and policy hashes, decision and rationale, correlation and causation IDs, the previous event hash and its own hash.

### Integrity (decision O-09)

- Each event hash is SHA-256 over the canonical JSON of the envelope (sorted keys, no extra whitespace), which includes the previous hash.
- After every promotion the Controller commits the latest sequence number and chain hash to the control ref as a checkpoint.
- Verification at startup and on demand checks the chain and the checkpoints. A mismatch is an integrity incident.

### Payloads and redaction

The chain stores references and hashes. Large or sensitive payloads, such as diff excerpts, logs and provider responses, live in the artifact store. Redaction deletes the payload, keeps its hash in the chain and adds a `PAYLOAD_REDACTED` event. Secrets never enter an envelope.

### Notifications

The operator is notified of a decision awaiting approval, a gate hold, a failure or timeout, a stalled run, a security event, a task that needs recovery, a pending reminder, and completion. Each notification and its delivery status is a ledger event.

### Ledger screen

The ledger has its own screen, reached from an options menu on the main task fragment. That menu can also hold other non-critical access to keep the main screen uncluttered. The screen is read-only and provides:

- a list, newest first, with filters by category, role and stage, and text search;
- an entry detail view;
- multi-select, with **copy** of the selected entries as readable text;
- **export** of selected or all entries as JSON Lines and as readable Markdown;
- the chain verification status.

### Other operator screens

- **Main task screen:** active role and stage, authoritative candidate SHA, one gate status line, and anything waiting on the operator.
- **Approval screen:** the exact submission and SHA, the packet with its advisory submissions, changed paths, validation results, detected factors, limitations, and what approve and reject will cause.
- **Contract screen:** roles, order, gates, paths, hashes and the revision history, with the locked, superseded and imported status of prior work.

The interface never implies that an agent has authority it does not hold.

### Observability

Structured logs and metrics with correlation IDs cover scheduling, stage transitions, gate holds, validation failures, retries, promotions, reconciliation, provider failures and operator decision latency. They contain no secrets and no unnecessary source content.

## Artifacts, retention and delivery

### Candidate and artifact lineage

The candidate has a stable identity and a chain of immutable commits. The Controller records the parent commit of every locked stage. Advisory outputs are stored separately under `artifacts/<role>/<run>/` on their run refs and in the app’s artifact store. An advisory artifact is never part of the candidate unless the Executor applies it and the normal approval process accepts it. Superseded artifacts stay available for audit and are clearly marked.

### Retention (decision O-08)

| Material | Rule |
| --- | --- |
| Approved and locked submissions and artifacts, including superseded ones | Kept for the life of the task record. They may be archived with their hashes preserved and remain retrievable. They are never deleted |
| Rejected, failed and superseded-unapproved submissions | Kept 30 days by default, then purged. The ledger keeps their hashes and a tombstone event |
| Quarantined security material | Kept until the operator clears it |
| Ledger events | Kept for the life of the task record |
| Agent run refs | Deleted from GitHub after the retention period, unless they hold approved work |

### Final delivery (decision O-13)

Completion and delivery are separate. When the completion criteria are met, the task is `COMPLETED` and the candidate holds the final accepted state. Delivery is a distinct operator action: the Controller merges the candidate into `main` or opens a pull request, as chosen at provisioning. Delivery is recorded in the ledger together with the manifest.

### Delivery manifest

The manifest lists the task and final contract revision, the final candidate commit, the accepted Executor submissions, the advisory evidence, any unresolved or waived findings, the operator approvals, the ruleset and policy versions, and the ledger range with its last checkpoint.

## Resolved decisions register

Every resolution below is a proposed default. The operator confirms each one before release.

| ID | Decision | Resolution | Section |
| --- | --- | --- | --- |
| O-01 | Role catalogue | Five templates: Executor, Planner, Reviewer, Tester, Security Reviewer. Documentation is an Executor stage | 4 |
| O-02 | Gate catalogue and precedence | Nine factors, four precedence tiers, three platform-mandatory | 6 |
| O-03 | Path canonicalization | Validate the Git tree diff on the immutable SHA with the seven-step algorithm | 7 |
| O-04 | Workspace isolation | Repository-boundary enforcement plus ref verification and diff validation. No dependence on agent sandboxes | 7 |
| O-05 | Transaction protocol | Durable intent, non-force ref update, read-back, second transaction, recovery from the remote ref | 8 |
| O-06 | Retry limits | 2 automatic retries for transport errors only. Escalate to the operator after 3 consecutive failed or rejected attempts | 9 |
| O-07 | Locked-stage correction | A contract revision with a prefix import. No separate corrective mechanism | 6 |
| O-08 | Artifact retention | Approved material never deleted. Unapproved material purged after 30 days, with tombstones | 11 |
| O-09 | Ledger integrity | SHA-256 hash chain plus checkpoints on the control ref | 10 |
| O-10 | Operator delegation | None in v1. A single operator | 6 |
| O-11 | Parallel execution | Sequential in v1. The schema stays DAG-capable | 4, 6 |
| O-12 | Provider cancellation | Best effort. Record the tip SHA and ignore later activity | 9 |
| O-13 | Final promotion | Distinct from stage approval. Delivery is a separate operator action with a manifest | 11 |
| O-14 | Late findings in locked stages | Handled by revision with prefix import | 6 |

### Clarifications of earlier rules, for confirmation

| ID | Clarification |
| --- | --- |
| C-01 | “An approved role submission cannot be executed again” applies to the same submission and inputs. An advisory run against a new pinned SHA is a new run. Advisory submissions bound to a rejected Executor SHA are superseded, never approved |
| C-02 | Each contract revision has its own candidate ref, so the candidate never moves backward and earlier candidates are never rewritten |
| C-03 | Ungated stages are validated but locked only when a later gate or the role approval covers them. The operator always decides on the final role submission |
| C-04 | The Executor may rerun after a rejection without a revision, until its work is approved. After approval, any change to that work needs a revision |

## First-release scope and acceptance criteria

### Required in the first release

1. Versioned execution contracts with operator confirmation and activation checks
2. Exactly-one-Executor rule and the Executor and advisory distinction
3. Role input and output schemas with pinned inputs
4. Linear role order on a DAG-capable model
5. Repository-boundary enforcement, separate agent identity, ref verification and diff validation
6. Generated rulesets, standard `AGENTS.md` and hash verification
7. Atomic stages, locking, rejection and rerun
8. Review packets
9. Operator approval and rejection bound to a submission and SHA
10. Gates, gating factors and precedence
11. Contract revision with prefix import
12. Durable hash-chained ledger, notifications and the ledger screen
13. Timeout, retry, pause and cancel handling
14. Promotion protocol, restart reconciliation and replay protection
15. Retention rules and the final delivery manifest
16. Security and fault-injection acceptance tests

### Deferred, with compatible interfaces kept

- Parallel branches of the role graph
- Delegated operators
- Advanced risk scoring and automated gate tuning
- Provider capability routing
- Reusable contract profiles and cross-task role templates
- Signed or externally anchored ledger checkpoints
- Advanced dashboards

Deferral never weakens security, candidate integrity, approval, transaction or recovery requirements.

### Acceptance criteria

Production acceptance needs demonstrated evidence for each applicable item.

**Contract and roles**

- [ ] Invalid contracts cannot be activated, including zero or two Executors, cycles and unsafe paths.
- [ ] Every run is bound to an immutable revision and input manifest.
- [ ] Invalid or incomplete submissions are rejected before the operator sees them.

**Isolation and security**

- [ ] The agent identity cannot update candidate, control or `main` refs.
- [ ] Advisory roles cannot change candidate content, and any attempt is quarantined and logged.
- [ ] Every path validation case in section 7 is rejected, including case, Unicode, symlink, submodule and `.git` variants.
- [ ] Changes to `AGENTS.md`, `.bbranch`, workflow files and rulesets are rejected.
- [ ] Secrets never appear in prompts, rulesets, logs, ledger entries or artifacts.
- [ ] Forged, replayed and stale-epoch submissions cannot change state.

**Stages and review**

- [ ] A failed or rejected stage leaves the candidate unchanged.
- [ ] Ungated stages lock only when covered by a gate or role approval.
- [ ] Locked stages cannot be rerun within the same revision.
- [ ] Reruns create new identities and keep earlier attempts.
- [ ] Review packets supersede advisory submissions when the Executor is rejected.

**Governance**

- [ ] Approval binds to one submission and SHA.
- [ ] A blocking rejection halts dependent work. A non-blocking rejection cannot bypass a dependency or a platform-mandatory hold.
- [ ] Gate results show their evidence and policy version.
- [ ] A revision requires full confirmation, keeps history and honors prefix import rules.

**Reliability**

- [ ] A crash at each point of the promotion protocol recovers to a consistent state.
- [ ] Ambiguous state holds in `BLOCKED` and never continues.
- [ ] Duplicate commands cause no duplicate side effects.
- [ ] Timeouts and late responses behave deterministically.
- [ ] Completion is blocked while approvals or reconciliation are outstanding.

**Ledger and operations**

- [ ] The ledger chain and checkpoints verify, and tampering is detected.
- [ ] Redaction removes payloads and keeps hashes.
- [ ] The ledger screen supports filter, select, copy and export.
- [ ] The operator can always see the authoritative candidate SHA.
- [ ] The delivery manifest is complete and reproducible.

## Implementation increments and approval criteria

### Increments

Each increment needs its own acceptance evidence. A happy-path demonstration is not evidence of production readiness.

| Increment | Scope | Depends on |
| --- | --- | --- |
| 1. Control plane | Contract and revision model, task and stage state machines, ledger with hash chain, persistence and migrations. Includes a minimal ledger screen skeleton: event table, append function, list view | A1, A6 |
| 2. Roles and boundaries | Role definitions and schemas, ruleset and `AGENTS.md` generation, agent identity, ref layout and rulesets, ref verification | A2, A3, A7 |
| 3. Stage transactions | Run refs, diff validation, submission registration, promotion protocol, quarantine | Increments 1 and 2 |
| 4. Governance | Approval screen, review packets, gate engine and precedence, revisions with prefix import | Increment 3 |
| 5. Hardening | Restart reconciliation, idempotency, notifications, retention, delivery manifest, full ledger screen, security and fault-injection suites | Increment 4 |

Increment 1 can start as soon as assumptions A1 and A6 are confirmed. Increment 2 needs A2 and A3 confirmed first, because they decide whether enforcement is preventive or detective.

### Engineering deliverables before release

1. Component design: Controller, run ingestion, validator, gate engine, candidate manager, ledger, notification service and storage boundaries
2. State machine tables for task, stage, submission, packet and promotion
3. Data model, event types and migration plan
4. Threat model and test plan covering section 7
5. Fault-injection plan for every crash point in the promotion protocol
6. Gate catalogue with detection rules and the default thresholds
7. Operator screen designs for approval, contract and ledger
8. Migration plan from the current Build Branch implementation

### Production approval criteria

The specification is approved for production only when:

1. every mandatory requirement has an owning component;
2. the proposed defaults in section 12 and assumptions A1 to A7 are confirmed or replaced;
3. the data contracts, threat model and recovery design are reviewed;
4. acceptance tests trace to requirements;
5. the plan preserves existing Build Branch module boundaries;
6. no critical requirement depends on agent instructions or agent self-reporting.

Release additionally requires the acceptance evidence in section 13.
