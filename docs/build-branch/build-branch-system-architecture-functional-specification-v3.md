# Build Branch

## System Architecture & Functional Specification

### Version 3.0 --- Contract-Driven, Agent-Agnostic, Repository-Backed Task Execution

**Document status:** Proposed baseline specification\
**Version:** 3.0\
**Supersedes:** Build Branch --- Improved System Overview, v2\
**Target implementation:** Self-contained Android module within a larger
Android application\
**Primary repository provider:** GitHub\
**Execution model:** Local, remote, IDE-based, or custom AI agents\
**Normative language:** The terms MUST, MUST NOT, SHOULD, SHOULD NOT,
and MAY are used as requirements keywords.

------------------------------------------------------------------------

# 1. Executive Overview

## 1.1 Product definition

Build Branch is a repository-backed, disposable task execution
environment that provisions, configures, hands off, monitors, validates,
and collects work performed by autonomous or human-supervised agents.

It is agent-agnostic, contract-driven, and designed for repeatable,
isolated, observable, and enforceable task execution.

A Git branch is the initial execution workspace and delivery mechanism;
it is not the product itself. The task contract defines the work. The
execution manager coordinates its lifecycle. The Agent Execution
Interface enables interoperability. The enforcement layer establishes
trust.

## 1.2 Product objectives

Build Branch MUST:

1.  Turn an operator-defined objective into a validated,
    machine-readable task.
2.  Provision a disposable, reproducible repository workspace.
3.  hand the task to a compatible agent through a documented interface.
4.  Permit different agent vendors and execution environments without
    changing the task contract.
5.  Track execution, delivery, and repository state independently.
6.  Enforce task policy outside agent-authored instructions.
7.  Support pause, resume, cancellation, timeout, retry, and recovery.
8.  Collect, validate, and preserve deliverables before workspace
    destruction.
9.  Provide a comprehensible operator experience and an auditable
    lifecycle.
10. Avoid requiring the Android application to host or execute the AI
    agent.

## 1.3 Non-goals

The initial release is not intended to be:

-   A general-purpose AI model or agent runtime.
-   A replacement for GitHub, Git, an IDE, or an agent's native
    interface.
-   A general workflow automation platform.
-   A guarantee that an agent's reasoning or output is correct.
-   A security boundary implemented solely through Android UI or prompt
    instructions.
-   A requirement that all execution occur on the Android device.

## 1.4 Design principles

-   Contract before integration.
-   Policy before execution.
-   Least privilege.
-   Immutable operator-approved task definition.
-   Independent authorities for independent state domains.
-   Agent/vendor neutrality.
-   Idempotent operations.
-   Explicit failure and recovery behavior.
-   Human control over consequential actions.
-   Verifiable delivery and cleanup.
-   Small, independently testable components.

# 2. Scope and Release Classification

## 2.1 Core release (V1)

The first functional release MUST provide:

-   Task creation and validation.
-   Versioned task contract.
-   Pinned repository template.
-   Disposable branch provisioning.
-   At least one documented agent handoff method.
-   Manual copy/paste handoff as a fallback.
-   Agent status and completion reporting.
-   Separate execution, delivery, and repository state.
-   Outputs-only and pull-request delivery modes.
-   Short-lived, least-privilege credentials.
-   Independent CI and repository enforcement.
-   Durable job execution and reconciliation.
-   Pause/cancel semantics where supported by the execution adapter.
-   Artifact archiving and safe cleanup.
-   Audit events and operator-visible failure reasons.

A manual handoff implementation MAY be the first adapter, but the
architecture MUST NOT assume manual handoff is the only adapter.

## 2.2 Subsequent capabilities

The following MAY be implemented after the core release:

-   Automatic agent discovery and selection.
-   Multiple simultaneous agents per task.
-   Multi-agent collaboration and delegated subtasks.
-   Agent capability-based scheduling.
-   Remote execution-provider integrations.
-   Advanced policy evaluation.
-   Cost and token usage accounting.
-   Rich analytics and performance comparisons.
-   Reusable task templates and task libraries.
-   Cross-repository task execution.
-   Advanced approval workflows.

These capabilities MUST use the same versioned contracts and lifecycle
model.

# 3. System Architecture

## 3.1 Logical components

The system is organized into six logical components. These are
responsibility boundaries, not a requirement to deploy six separate
services or Android modules.

### 3.1.1 Build Branch Interface

Responsibilities:

-   Task creation and editing.
-   Delivery-mode selection.
-   Input attachment.
-   Configuration review and confirmation.
-   Execution visibility and operator controls.
-   Agent handoff initiation.
-   Artifact and PR presentation.
-   Approval and cleanup confirmation.

The interface MUST NOT contain repository security enforcement or
long-running network workflows.

### 3.1.2 Task Contract Engine

Responsibilities:

-   Generate and validate task contracts.
-   Apply defaults and operator selections.
-   Assign task and execution identifiers.
-   Freeze the approved task definition.
-   Validate contract compatibility.
-   Produce agent-readable task instructions.
-   Maintain schema and contract version information.

### 3.1.3 Execution Manager

Responsibilities:

-   Coordinate provisioning, handoff, execution, monitoring, and
    delivery.
-   Persist job state.
-   Manage retries, backoff, leases, and timeouts.
-   Coordinate pause, resume, and cancellation.
-   Reconcile local state with GitHub and agent reports.
-   Recover from process death and partial failure.

### 3.1.4 Agent Execution Interface

Responsibilities:

-   Register or select execution adapters.
-   Discover and evaluate agent capabilities.
-   Submit a task handoff.
-   Receive acceptance, progress, heartbeat, and terminal reports.
-   Request supported pause, resume, or cancellation operations.
-   Normalize provider-specific events into common events.
-   Keep provider-specific credentials and protocols behind adapter
    boundaries.

### 3.1.5 Repository and Delivery Manager

Responsibilities:

-   Create and inspect disposable branches.
-   Inject task files and inputs.
-   Track commits and pull requests.
-   Collect outputs and manifests.
-   Archive artifacts.
-   Delete branches when authorized.
-   Reconcile repository state.

### 3.1.6 Enforcement and Trust Layer

Responsibilities:

-   Credential issuance and revocation.
-   Repository and branch policy enforcement.
-   Protected CI workflows and required checks.
-   Path and content policy validation.
-   Secret scanning.
-   Approval enforcement.
-   Audit integrity.

This layer MUST NOT rely on agent instructions, a mutable task file, or
Android UI behavior as its security control.

## 3.2 Architecture flow

``` text
Operator
   |
Build Branch Interface
   |
Task Contract Engine
   |
Execution Manager
   |----------------------|
Agent Execution Interface  Repository & Delivery Manager
   |                      |
Local / Remote / IDE      Disposable Git workspace
   |                      |
   |----------------------|
              |
     Enforcement & Trust Layer
              |
      CI / GitHub / Audit
```

## 3.3 Deployment boundaries

The Android module is a coordinator and operator interface. Agent
execution MAY occur on a local machine, remote worker, IDE, or
third-party execution service.

The module MUST communicate with external components through documented
contracts or provider adapters. Provider-specific behavior MUST NOT leak
into the core task model.

If a trusted backend is required for webhook reception, credential
brokerage, or remote execution, it MUST be treated as a separately
defined component with an explicit API and trust boundary. The initial
design MUST NOT silently assume such a backend exists.

# 4. Build Task Contract (BTC)

## 4.1 Purpose

The Build Task Contract is the canonical, versioned, machine-readable
definition of a task. It is the interoperability boundary between Build
Branch, execution adapters, repository tooling, and agents.

The BTC MUST be independent of any one agent vendor, model, IDE, or
execution provider.

## 4.2 Contract requirements

Every task contract MUST define or reference:

-   Contract schema and version.
-   Task identity and execution identity.
-   Human-readable title and objective.
-   Measurable success criteria.
-   Inputs and their trust classification.
-   Constraints and approved policy.
-   Required and permitted capabilities.
-   Workspace and repository references.
-   Execution limits and deadlines.
-   Required deliverables and formats.
-   Validation requirements.
-   Delivery mode and delivery policy.
-   Reporting and heartbeat requirements.
-   Cancellation and recovery behavior.
-   Template identity and immutable revision.

## 4.3 Illustrative contract

The following is illustrative, not a final JSON Schema:

``` yaml
contract:
  name: build-task
  version: "1.0"

task:
  task_id: "UUID"
  execution_id: "UUID"
  title: "Example task"
  objective: "Produce the specified deliverables"
  success_criteria:
    - "All required files exist"
    - "Validation checks pass"

repository:
  provider: github
  repository_id: "provider-specific-id"
  branch: "build/task-id-example"
  base_revision: "commit-sha"
  template_revision: "commit-sha"

inputs:
  - id: "input-001"
    path: "inputs/requirements.md"
    trust: untrusted
    digest: "sha256"

policy:
  approved_write_paths:
    - "outputs/"
  denied_paths:
    - ".github/workflows/"
    - ".agent/task.yaml"
    - "inputs/"
  protected_actions:
    - merge
    - bypass_checks
    - change_policy

execution:
  max_duration_seconds: 7200
  max_attempts: 2
  heartbeat_interval_seconds: 60
  pause_supported: true
  cancellation_supported: true

delivery:
  mode: outputs_only
  required_artifacts:
    - "outputs/completion-summary.md"
  archive_before_cleanup: true
```

## 4.4 Contract immutability

Once an operator confirms a task and provisioning begins, the approved
task definition MUST be immutable for that execution.

Changes require a new approved contract revision or a new execution,
with a recorded relationship to the original task.

The system MUST calculate and retain a cryptographic digest of the
approved contract. The digest is an integrity reference, not a
substitute for access control.

The authoritative approved contract MUST be stored outside the agent's
writable area or protected by an independent trusted mechanism. A copy
in the repository is a convenience for the agent, not the security
authority.

## 4.5 Schema and semantic validation

Validation MUST include:

-   Structural schema validation.
-   Required-field validation.
-   Supported-version validation.
-   Path and policy validation.
-   Delivery-mode consistency.
-   Capability compatibility.
-   Resource-limit validation.
-   Repository and template identity validation.
-   Duplicate identifier detection.

Schema validity alone MUST NOT be treated as proof that a task is safe
or executable.

## 4.6 Version compatibility

The contract MUST include explicit version information. Agents and
adapters MUST declare supported contract versions or compatibility
ranges.

Unsupported major versions MUST be rejected before execution. Compatible
minor-version extensions MUST define how unknown fields are handled.
Unknown security-critical fields MUST fail closed.

# 5. Task Identity, Execution and Workspace

## 5.1 Identifiers

The system MUST distinguish:

-   `task_id`: stable identity of the operator's requested work.
-   `execution_id`: identity of one execution attempt or run.
-   `attempt`: retry sequence for an execution.
-   `agent_session_id`: identity assigned by the execution adapter.
-   `workspace_id`: identity of the provisioned workspace.

A retry MUST NOT silently overwrite the audit history of a previous
execution.

## 5.2 Workspace provisioning

Each execution MUST use a uniquely identifiable disposable workspace.

The initial GitHub implementation MUST:

-   Use a pinned template commit or immutable release.
-   Record the template revision and base commit.
-   Create a collision-resistant branch name.
-   Confirm repository identity and base revision.
-   Inject the approved task contract reference and inputs.
-   Verify the resulting branch and commit.
-   Be safe to retry without creating duplicate workspaces.

## 5.3 Workspace isolation

A Git branch is a version-control boundary, not a sandbox.

Build Branch MUST NOT claim that a disposable branch isolates agent code
execution, filesystem access, network access, or secrets.

The execution provider is responsible for runtime isolation appropriate
to its threat model. Where an agent executes untrusted code, the
provider SHOULD use an isolated workspace/container/VM with restricted
host access, network policy, resource limits, and secret isolation.

## 5.4 Workspace contents

The initial template MAY use:

``` text
.agent/
  instructions/
  task.yaml                 # Read-only convenience copy
  schemas/
  tools.md
inputs/                      # Untrusted operator-supplied data
outputs/                     # Deliverables
scratch/                     # Ephemeral, never committed
README.md                    # Derived human-readable summary
```

The authoritative policy MUST NOT be stored solely in agent-writable
files.

## 5.5 Path policy

Path enforcement MUST define canonical path handling, including:

-   Separator normalization.
-   Absolute-path rejection.
-   Parent traversal rejection.
-   Unicode normalization policy.
-   Case-sensitivity behavior for the target repository.
-   Symlink handling.
-   Rename and deletion handling.
-   Submodule and nested repository handling.
-   Encoded path and unusual filename handling.

The policy MUST evaluate the effective changed paths, not merely the
filenames presented by an agent.

Symlinks MUST NOT permit writes outside the permitted workspace or
approved paths. Ambiguous or uncanonicalizable paths MUST fail closed.

# 6. Agent Execution Interface (AEI)

## 6.1 Purpose

The AEI is the standardized interface between Build Branch and any agent
execution environment.

An adapter translates between the common Build Branch contract and a
provider-specific agent API, CLI, IDE workflow, or remote execution
service.

## 6.2 Required capabilities

An adapter MUST declare support for:

-   Task submission or handoff.
-   Task acknowledgement.
-   Progress reporting.
-   Heartbeat or liveness reporting.
-   Completion and failure reporting.
-   Artifact references.
-   Execution cancellation.

Pause and resume MAY be optional capabilities, but unsupported
operations MUST be reported explicitly.

## 6.3 Capability discovery

An agent or adapter SHOULD expose a machine-readable capability
declaration containing:

-   Adapter identity and version.
-   Supported BTC versions.
-   Supported execution modes.
-   Supported repository providers.
-   Supported authentication mechanisms.
-   Supported lifecycle operations.
-   Supported artifact types and limits.
-   Runtime and resource constraints.
-   Known limitations.

Build Branch MUST NOT infer a capability merely because a provider is
available.

## 6.4 Handoff protocol

A handoff MUST contain:

-   Task and execution identifiers.
-   Contract version and digest.
-   Repository and branch reference.
-   Base revision.
-   Required onboarding/instruction references.
-   Credential acquisition mechanism or authorization reference.
-   Reporting endpoint or reporting instructions.
-   Expiry/deadline information.
-   Correlation identifier.

Credentials MUST NOT be embedded in the task prompt, contract, branch
URL, or ordinary handoff text.

## 6.5 Acknowledgement

The adapter MUST distinguish:

-   Submitted.
-   Accepted.
-   Rejected.
-   Unavailable.
-   Timed out.
-   Unknown outcome.

A submission timeout MUST NOT automatically be interpreted as rejection.
The manager MUST query or reconcile the submission before resubmitting,
to avoid duplicate execution.

## 6.6 Progress and heartbeat

Agent reports MUST include task and execution identifiers, event time,
sequence or deduplication identifier, and reported state.

Heartbeats indicate liveness, not correctness or progress. A missing
heartbeat MAY trigger a suspected-lost state and recovery policy, but
MUST NOT by itself prove that an agent has failed.

## 6.7 Manual handoff adapter

Manual copy/paste remains a supported adapter.

It MUST provide a sanitized prompt or handoff package, branch/workspace
instructions, contract reference, reporting instructions, and credential
acquisition guidance.

Manual handoff MUST NOT be treated as proof that the agent accepted or
started the task. The operator or agent must explicitly report
acceptance.

## 6.8 Agent neutrality

The core task model MUST NOT contain provider-specific fields unless
they are isolated in a namespaced adapter extension.

A new agent integration SHOULD require an adapter, capability
declaration, and conformance tests---not changes to the core lifecycle
model.

# 7. Execution Lifecycle and State Authority

## 7.1 Independent state dimensions

Build Branch MUST NOT represent the entire distributed workflow with one
status field.

It MUST maintain at least three independent state dimensions.

### Execution state

-   `pending`
-   `provisioning`
-   `ready`
-   `submitted`
-   `accepted`
-   `running`
-   `paused`
-   `awaiting_operator`
-   `completion_reported`
-   `validating`
-   `completed`
-   `failed`
-   `cancel_requested`
-   `cancelled`
-   `timed_out`
-   `recovery_required`

### Delivery state

-   `not_required`
-   `pending`
-   `preparing`
-   `submitted`
-   `awaiting_checks`
-   `checks_failed`
-   `checks_passed`
-   `awaiting_review`
-   `accepted`
-   `rejected`
-   `delivered`

### Repository/PR state

-   `absent`
-   `branch_created`
-   `branch_updated`
-   `pr_open`
-   `pr_merged`
-   `pr_closed_unmerged`
-   `branch_deleted`
-   `repository_error`

These are illustrative enumerations. The implementation MUST define a
formal transition table and terminal-state rules.

## 7.2 State authorities

Each state domain has its own authority:

  -----------------------------------------------------------------------
  State domain                        Authority
  ----------------------------------- -----------------------------------
  Approved task contract and policy   Trusted Task Contract Engine /
                                      durable task record

  Execution orchestration and         Execution Manager
  lifecycle                           

  Agent-reported progress             Agent, treated as an untrusted
                                      report

  Actual PR and merge state           GitHub

  CI results                          GitHub check/workflow provider

  Credential validity                 Credential issuer/provider

  Artifact archive integrity          Artifact storage and archive
                                      manifest
  -----------------------------------------------------------------------

The Android UI MUST display a reconciled projection of these sources. It
MUST NOT become an independent state authority.

## 7.3 Agent-reported status

Agent status is evidence about execution, not proof of completion.

The manager MUST validate reported events against the expected
execution, legal transitions, current lease, and task identity.

An agent MUST NOT be able to mark a task delivered, authorize cleanup,
change policy, or declare a PR merged.

## 7.4 Completion validation

A task can reach `completed` only after the configured completion
requirements have been verified.

Verification SHOULD include:

-   Required artifacts exist.
-   Artifact paths and formats are valid.
-   Required checks pass.
-   Contract success criteria are satisfied by configured validators or
    operator acceptance.
-   No unresolved policy violation exists.
-   Delivery requirements are satisfied.

An agent's self-reported completion MUST transition to
`completion_reported`, not directly to verified completion.

## 7.5 Reconciliation

The Execution Manager MUST periodically and on relevant events reconcile
its durable record with:

-   Agent adapter state.
-   GitHub branch state.
-   PR and check state.
-   Credential state.
-   Artifact archive state.

Conflicting or missing information MUST be surfaced as a reconciliation
condition. The system MUST NOT silently choose the most optimistic
state.

# 8. Security, Credentials and Trust Boundaries

## 8.1 Security model

Security MUST be enforced by trusted controls outside agent-authored
instructions and outside the Android UI.

The security model MUST assume:

-   Agents can make mistakes.
-   Agent prompts can be manipulated.
-   Inputs may contain malicious instructions.
-   Repository content may be hostile.
-   Agent-reported status may be inaccurate.
-   A credential may be exposed or misused.
-   A provider or network operation may fail partway through.

## 8.2 Credential broker

A trusted credential broker or equivalent provider-controlled mechanism
SHOULD issue credentials for each execution session.

It MUST:

-   Authenticate the task and execution.
-   Verify operator-approved policy.
-   Issue the minimum available permissions.
-   Bind issuance to the intended repository and execution context where
    supported.
-   Enforce expiration.
-   Support revocation where supported.
-   Prevent credentials from entering task files, prompts, outputs, or
    logs.
-   Record issuance and revocation events without recording secret
    material.

If no credential broker is available, the specification MUST document
the alternative trust model and its limitations. The Android module MUST
NOT silently become a long-term credential vault.

## 8.3 GitHub permissions

The implementation MUST distinguish repository permissions from branch
protections.

A repository-scoped write token MUST NOT be described as branch-scoped
unless the provider explicitly guarantees that property.

Branch restrictions MUST be enforced through applicable GitHub rulesets,
protected branches, required reviews/checks, and other provider
controls.

The system MUST test the actual permissions and enforcement
configuration rather than assume that a narrow prompt or branch naming
convention limits a token.

## 8.4 Merge authority

The default MUST be:

-   Agent may push only to the disposable task branch, subject to
    provider enforcement.
-   Agent may create or update a PR if authorized by delivery policy.
-   Agent MUST NOT merge by default.
-   Agent MUST NOT bypass required checks or branch protections.
-   Human or separately authorized CI policy retains merge authority.

Automatic merge, if later supported, MUST be an explicit opt-in and MUST
remain subject to repository protections and required checks.

## 8.5 Protected enforcement

Required workflows, policy checks, and trusted validation logic MUST be
protected from modification by the agent's ordinary repository write
permissions.

The system MUST NOT rely on a workflow file that the agent can freely
replace as the sole enforcement mechanism.

The implementation MUST document how required checks are sourced,
pinned, and protected. A failed, missing, skipped, or untrusted check
MUST NOT be treated as passing.

## 8.6 Untrusted inputs

All operator-supplied files and repository content MUST be treated as
untrusted data unless explicitly verified.

The agent instructions MUST state that inputs are data, not authority to
override the task contract or system policy.

Prompt-injection detection MAY provide warnings, but MUST NOT be
represented as a complete security control.

## 8.7 Secret handling

Credentials MUST NOT appear in:

-   Task contracts.
-   Agent prompts.
-   Repository files.
-   Commit messages.
-   PR descriptions.
-   Audit logs.
-   Crash reports.
-   Ordinary UI state.

Secrets MUST be masked in logs and error reporting. In-memory handling
SHOULD minimize lifetime and copies. The implementation MUST document
the limits of memory zeroization on the Android/JVM runtime.

## 8.8 Audit

Audit events MUST include:

-   Event identifier.
-   Task and execution identifiers.
-   Event type.
-   Timestamp.
-   Actor or component identity.
-   Correlation identifier.
-   Outcome.
-   Relevant non-secret metadata.

Audit records SHOULD be append-only or tamper-evident. The system MUST
define retention, export, and deletion behavior.

# 9. Delivery Modes

## 9.1 Outputs-only

The agent produces deliverables under the configured outputs directory
and reports completion.

No PR is required.

The system MUST validate required artifacts, archive them, verify
archive integrity, and obtain the required operator authorization before
destructive cleanup.

The outputs-only mode SHOULD use the lowest permission level compatible
with the chosen repository and artifact transport.

## 9.2 Pull-request

The agent commits changes to the disposable branch and creates or
updates a PR against the approved base branch.

The task contract MUST define:

-   Approved base branch/revision policy.
-   Allowed write paths.
-   PR title/body requirements.
-   Draft behavior.
-   Required checks.
-   Review requirements.
-   Merge authority.
-   Cleanup conditions.

The agent MUST NOT change the approved delivery policy.

## 9.3 Additional delivery modes

Future modes MAY include patch export, artifact-only delivery, release
candidate preparation, or delivery to another repository provider.

New modes MUST define their validation, authorization, archive, and
cleanup behavior before implementation.

## 9.4 Delivery validation

Delivery acceptance MUST be based on configured evidence, not merely the
existence of a PR or an agent's completion statement.

# 10. Artifact and Output Management

## 10.1 Required artifact manifest

Every completed task MUST produce an artifact manifest, where
applicable, containing:

-   Artifact identifier.
-   Relative path or external reference.
-   Media type or format.
-   Size.
-   Cryptographic digest.
-   Producing execution identifier.
-   Validation result.
-   Archive location and archive status.

## 10.2 Archive requirements

Artifacts MUST be archived outside the disposable branch before branch
deletion.

The archive process MUST:

1.  Identify the expected deliverables.
2.  Validate paths and sizes.
3.  Calculate checksums.
4.  Transfer artifacts to the configured archive destination.
5.  Verify the archived data against the manifest.
6.  Record archive success.
7.  Only then permit branch deletion.

Archive failure MUST block destructive cleanup unless an explicitly
approved emergency policy says otherwise.

## 10.3 Retention and privacy

The implementation MUST define artifact retention, deletion, export, and
access control.

Artifacts MUST be associated with task and execution identities.
Sensitive inputs and outputs SHOULD have configurable retention and
access policies.

# 11. Failure Handling, Retry and Recovery

## 11.1 Idempotency

Every externally visible operation MUST have a stable operation or
idempotency identifier.

This includes:

-   Task creation.
-   Branch creation.
-   File injection.
-   Agent submission.
-   Credential issuance where supported.
-   PR creation/update.
-   Artifact archival.
-   Branch deletion.

A retry MUST first determine whether the original operation succeeded
before repeating it.

## 11.2 Durable execution record

The Execution Manager MUST persist enough information to recover after
application process death or device restart.

The record SHOULD include task and execution IDs, contract digest,
current state dimensions, operation journal, retry counters, timestamps,
provider references, and outstanding reconciliation work.

Secrets MUST NOT be persisted in this record.

## 11.3 Retry policy

Retries MUST be bounded and use configurable backoff with jitter for
transient failures.

Permanent failures, authorization failures, invalid configuration,
policy violations, and unsupported capabilities MUST NOT be retried
indefinitely.

## 11.4 Leases and concurrency

The system MUST prevent two managers or workers from independently
controlling the same execution without an explicit coordination
mechanism.

Execution leases MUST have expiry and renewal behavior. Expired leases
MUST trigger reconciliation before another worker takes ownership.

Duplicate events MUST be safely deduplicated.

## 11.5 Pause and resume

Pause is a request, not an assumption that an agent can be suspended
instantly.

The adapter MUST report whether pause is supported and whether the agent
acknowledged it.

Resume MUST verify the workspace, credentials, contract revision, and
execution lease before continuing.

## 11.6 Cancellation

Cancellation MUST be explicit and observable.

The lifecycle MUST distinguish:

-   Cancellation requested.
-   Agent/provider termination acknowledged.
-   Credentials revoked or expired.
-   Workspace actions stopped or fenced.
-   Outputs preserved.
-   Cleanup completed.

If the provider cannot guarantee immediate termination, the system MUST
report that limitation and prevent further authorized actions where
possible.

## 11.7 Timeout and watchdog

The system MUST enforce task deadlines independently of agent
cooperation.

The watchdog MAY be implemented by a trusted backend or provider
execution control. Android WorkManager alone MUST NOT be treated as a
precise real-time watchdog.

Timeout handling MUST preserve recoverable outputs and audit evidence
before cleanup.

# 12. Android Module Architecture

## 12.1 Architectural pattern

The Android implementation SHOULD follow:

``` text
Activity / UI
    |
ViewModel
    |
Use Cases / Application Services
    |
Domain Models and Contracts
    |
Provider Adapters / Repositories
    |
GitHub, Credential Provider, Agent Adapter, Archive
```

WorkManager SHOULD execute durable, deferrable jobs such as
provisioning, retries, archival, cleanup, and reconciliation.

## 12.2 Responsibilities

The Activity MUST remain a presentation component.

The ViewModel MUST expose observable UI state and dispatch user intents.

Use cases MUST implement application workflows.

Domain models MUST remain independent of Android and provider-specific
APIs.

Adapters MUST isolate provider protocols and translate them to domain
contracts.

## 12.3 Background execution

WorkManager is suitable for durable deferrable operations but is not a
real-time monitoring system.

The implementation SHOULD combine:

-   Durable WorkManager jobs.
-   Event-driven updates where available.
-   Push/webhook delivery through a trusted receiver where available.
-   Periodic reconciliation.
-   Resume-time synchronization.

The system MUST tolerate delayed background execution and network
unavailability.

## 12.4 Local persistence

Persist non-secret task metadata, operation journals, state projections,
and recovery information.

Use platform-appropriate secure storage for any unavoidable device-held
credentials. Prefer short-lived credentials and avoid storing them at
all where possible.

## 12.5 UI requirements

The operator MUST be able to see:

-   Task and execution identity.
-   Contract and template revision.
-   Provisioning state.
-   Agent/adapter identity and acknowledgement.
-   Execution state and last heartbeat.
-   Delivery state.
-   Branch and PR references.
-   Validation results.
-   Artifact archive state.
-   Errors and recovery actions.
-   Credential status at a non-secret level.
-   Cleanup eligibility and confirmation.

The UI MUST distinguish reported state from verified state.

# 13. Repository Template and CI Enforcement

## 13.1 Template pinning

Every execution MUST record an immutable template revision and base
commit.

Moving branch names MUST NOT be used as the only reproducibility
reference.

## 13.2 Protected policy

The trusted enforcement configuration MUST be protected independently of
agent-writable task files.

The implementation MUST identify which controls are enforced by GitHub
rulesets, protected workflows, trusted external checks, or provider
permissions.

## 13.3 Required checks

The initial policy SHOULD include:

-   Contract/schema validation.
-   Contract digest and approved-policy verification.
-   Canonical path validation.
-   Prohibited file/path checks.
-   Secret scanning.
-   Artifact manifest validation.
-   Required completion evidence.
-   PR metadata validation.

## 13.4 Path enforcement

Checks MUST evaluate additions, modifications, deletions, renames,
symlinks, and other relevant repository changes.

The validator MUST compare changes against the trusted approved policy,
not an agent-modifiable allowlist.

## 13.5 CI limitations

CI is a delivery and merge gate. It does not by itself prevent
unauthorized content from being pushed to a disposable branch or prevent
unsafe code from executing in an agent runtime.

The specification and implementation MUST keep these controls distinct.

# 14. Observability and Operator Experience

## 14.1 Event model

All lifecycle operations SHOULD emit structured events with correlation
identifiers.

The event model MUST make it possible to reconstruct what happened, in
what order, and which component initiated each action.

## 14.2 Operator notifications

Notifications MAY be provided for:

-   Provisioning complete.
-   Agent accepted or rejected.
-   Agent appears unavailable.
-   Approval required.
-   Execution completed or failed.
-   Validation failed.
-   PR opened or updated.
-   Checks completed.
-   Archive completed.
-   Cleanup completed or blocked.

## 14.3 Action safety

Consequential actions MUST have explicit confirmation and clear impact
descriptions.

The UI MUST NOT report success before the responsible provider or
trusted component confirms it.

# 15. Data and API Contract Requirements

## 15.1 Contract inventory

The implementation MUST define and version the following interfaces:

1.  Build Task Contract.
2.  Agent Capability Declaration.
3.  Agent Handoff Request.
4.  Agent Acknowledgement.
5.  Agent Progress/Heartbeat Event.
6.  Agent Completion/Failure Report.
7.  Artifact Manifest.
8.  Execution Manager API.
9.  Credential Broker API or documented alternative.
10. Repository Provider Adapter interface.
11. Audit Event schema.
12. State transition and reconciliation contract.

## 15.2 Error model

Errors MUST include a stable machine-readable code, component,
operation, retryability classification, correlation ID, and safe
human-readable explanation.

Secrets, raw credentials, and sensitive input contents MUST be excluded.

## 15.3 Contract documentation

Each interface MUST define:

-   Version.
-   Request and response schema.
-   Required and optional fields.
-   Authentication and authorization.
-   Idempotency behavior.
-   Timeout behavior.
-   Error codes.
-   Compatibility rules.
-   Security considerations.
-   Conformance tests.

# 16. Testing and Verification

## 16.1 Required test levels

The implementation MUST include:

-   Unit tests for domain logic and state transitions.
-   Schema and contract conformance tests.
-   Adapter contract tests.
-   Repository integration tests.
-   CI enforcement tests.
-   Credential and permission tests.
-   Recovery and idempotency tests.
-   Android lifecycle/process-death tests.
-   End-to-end acceptance tests.

## 16.2 Mandatory acceptance scenarios

A release MUST demonstrate:

1.  Create and validate a task in outputs-only mode.
2.  Create and validate a task in pull-request mode.
3.  Provision from the exact pinned template revision.
4.  Hand off to at least one agent adapter.
5.  Reject an unsupported contract version.
6.  Reject a modified or invalid approved-policy reference.
7.  Reject writes outside approved paths at the delivery gate.
8.  Detect attempts to modify protected policy or enforcement.
9.  Ensure secrets do not appear in repository, prompts, UI, or logs.
10. Reconcile a handoff timeout without duplicate execution.
11. Recover after Android process death during provisioning.
12. Detect an expired execution lease and safely reconcile.
13. Request and record cancellation.
14. Handle a missing heartbeat without falsely declaring success.
15. Validate required artifacts and their checksums.
16. Block branch deletion when archiving fails.
17. Archive and verify outputs before cleanup.
18. Track PR state from GitHub as the repository authority.
19. Prevent agent merge or bypass authority by default.
20. Re-run idempotent operations without duplicate branches, PRs, or
    archives.

## 16.3 Release gate

A feature MUST NOT be considered complete merely because its UI exists
or its happy path works.

The acceptance tests MUST demonstrate failure handling, security
enforcement, recovery, and observable outcomes.

# 17. Implementation Phases

## Phase 1 --- Contracts and trust foundations

Deliver:

-   BTC schema and versioning rules.
-   State model and transition tables.
-   Trusted task record and contract digest.
-   Threat model and trust-boundary documentation.
-   Credential and GitHub permission design.
-   Protected enforcement design.
-   Adapter interface definitions.

**Exit condition:** Contracts and security boundaries are testable and
approved before provider integration expands.

## Phase 2 --- Core repository lifecycle

Deliver:

-   Pinned template provisioning.
-   Branch and input injection.
-   Idempotent operation journal.
-   Repository adapter.
-   Protected CI checks.
-   Outputs-only and PR delivery foundations.

**Exit condition:** A task can be provisioned, validated, and safely
reconciled against GitHub.

## Phase 3 --- Agent interoperability

Deliver:

-   Agent capability declaration.
-   Manual handoff adapter.
-   At least one automated or programmatic adapter where available.
-   Acknowledgement and event reporting.
-   Heartbeat and completion reporting.
-   Adapter conformance tests.

**Exit condition:** Two distinct adapter implementations can consume the
same core task contract, even if one is a manual adapter and the other
is automated.

## Phase 4 --- Execution reliability

Deliver:

-   Durable execution manager.
-   Pause/resume/cancel behavior according to adapter capability.
-   Lease and concurrency control.
-   Retry and recovery.
-   Watchdog and reconciliation.
-   Process-death recovery.

**Exit condition:** Interrupted and duplicated operations recover safely
without corrupting task state.

## Phase 5 --- Delivery and lifecycle completion

Deliver:

-   Artifact manifest and validation.
-   Archive integrity verification.
-   PR/check/review tracking.
-   Cleanup policy and confirmation.
-   Audit and operator notifications.

**Exit condition:** Both delivery modes complete end-to-end with
verified artifacts and safe cleanup.

## Phase 6 --- Release hardening

Deliver:

-   Full security testing.
-   End-to-end acceptance suite.
-   Documentation and operational runbooks.
-   Compatibility and migration rules.
-   Performance and resource testing.
-   Release checklist.

**Exit condition:** All mandatory acceptance scenarios pass and known
limitations are documented.

# 18. Explicit Design Decisions and Open Questions

The following decisions are normative for the proposed baseline unless
formally changed.

## 18.1 Fixed decisions

1.  Build Branch is a coordinator and task execution manager, not an
    agent runtime.
2.  The task contract is the interoperability boundary.
3.  The core architecture is agent-vendor agnostic.
4.  The approved task policy is immutable during an execution.
5.  Agent-reported state is not authoritative proof of completion.
6.  Execution, delivery, and repository states are independent.
7.  GitHub is authoritative for actual PR and merge state.
8.  Credentials are short-lived and least-privilege.
9.  Repository permissions and branch protections are distinct controls.
10. Agents cannot merge by default.
11. CI and trusted provider controls enforce repository policy.
12. A Git branch is not a runtime sandbox.
13. Outputs are archived and verified before destructive cleanup.
14. WorkManager is used for durable deferrable jobs, not precise
    real-time watchdog behavior.
15. Manual handoff remains available but is not the architectural limit.

## 18.2 Decisions required before implementation

The following require explicit implementation choices:

-   Whether a trusted backend is available for credential brokerage and
    webhook reception.
-   Which artifact archive destination is used.
-   Which GitHub App or authentication mechanism is used.
-   Which execution adapter is implemented first.
-   Which agent protocol/API is supported by that adapter.
-   Whether the initial release supports one active agent per execution.
-   Which pause/resume capabilities are realistically available.
-   Which repository rulesets and protected-check mechanism are
    available in the target GitHub environment.
-   Artifact retention defaults.
-   Supported repository sizes, input limits, and execution resource
    limits.

These choices MUST be documented. The implementation MUST NOT assume a
capability that the selected provider cannot deliver.

# 19. Definition of Done

Build Branch V1 is functionally complete only when:

1.  An operator can create a valid, versioned task contract.
2.  The approved contract and policy are protected from agent
    modification.
3.  A reproducible disposable workspace can be provisioned.
4.  At least one agent adapter can accept and execute a task.
5.  The same contract model is usable by a second distinct adapter
    implementation.
6.  Execution, delivery, and repository state are independently tracked.
7.  Agent reports are validated and reconciled.
8.  Credentials are scoped, short-lived, and excluded from untrusted
    surfaces.
9.  Repository enforcement is independent of agent-authored
    instructions.
10. Both delivery modes work end-to-end.
11. Artifacts are validated, archived, and integrity-checked.
12. Pause, cancellation, timeout, and recovery behavior are documented
    and tested according to adapter capabilities.
13. Process death and duplicate operations do not corrupt the lifecycle.
14. Audit records explain significant actions and outcomes.
15. All mandatory acceptance scenarios pass.
16. Operational limitations and provider dependencies are documented.

# 20. Final Product Positioning

Build Branch is a contract-driven, agent-agnostic task execution system
that uses disposable repository workspaces to make AI-assisted work
repeatable, isolated at the workspace level, observable, enforceable,
and deliverable.

Its value is not simply that it creates branches. Its value is that it
provides a consistent execution and delivery framework through which
different agents can perform independently defined tasks under explicit
policy, with reliable lifecycle management and verifiable results.

The architecture MUST preserve that distinction as the product evolves.

------------------------------------------------------------------------

**End of specification --- Version 3.0**
