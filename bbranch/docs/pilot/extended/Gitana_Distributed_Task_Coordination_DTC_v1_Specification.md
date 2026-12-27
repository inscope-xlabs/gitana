# Gitana Distributed Task Coordination (DTC)

## Version 1.0 --- Architecture and Requirements Specification

**Status:** Draft for architectural review\
**Version:** 1.0\
**Date:** 27 December 2026\
**Intended audience:** Gitana architecture, Android application, Build
Branch, agent-management, and future worker/integration implementers

------------------------------------------------------------------------

## Document purpose

This specification defines Gitana Distributed Task Coordination (DTC), a
transport-independent capability for registering, discovering,
synchronizing, assigning, transferring, recovering, and coordinating
repository-based tasks across Gitana-compatible devices and execution
environments.

DTC is intended to provide the distributed coordination foundation.
Build Branch is its first concrete task-execution consumer, not the
owner of the entire coordination architecture.

This is an architecture and requirements specification. It establishes
normative contracts, behaviours, boundaries, and acceptance
requirements. It does not prescribe a particular cloud vendor, backend
deployment, database, message broker, or Android implementation library.

## 1. Executive summary

Gitana tasks are intended to be repository-oriented, portable, and
worker-agnostic. A task must not become inseparable from the device on
which it was created or first executed.

Cross-device task continuity is more than copying task metadata. A
receiving environment must be able to establish the task's identity and
provenance, determine the authoritative task and execution state, obtain
required artifacts, establish execution authority, and continue safely
without overwriting newer work or duplicating an active execution.

DTC therefore defines seven logical responsibilities:

1.  Task registry and discovery.
2.  Synchronization and reconciliation.
3.  Ownership, assignment, and execution coordination.
4.  Execution continuity and recovery.
5.  Artifact and workspace transfer.
6.  Identity, trust, and authorization.
7.  Presence, observability, and diagnostics.

These are logical responsibilities, not a requirement to create seven
services or Android modules.

### 1.1 Normative language

The terms **MUST**, **MUST NOT**, **REQUIRED**, **SHOULD**, **SHOULD
NOT**, and **MAY** are normative. They indicate requirements or
recommendations for conforming implementations.

### 1.2 Primary outcome

A task created on one compatible Gitana environment can be registered,
discovered, assigned, executed, suspended, transferred, resumed, and
completed on another compatible environment without losing its logical
identity, provenance, relevant execution history, artifacts, or
authorization boundaries.

### 1.3 Non-goals for v1

DTC v1 does not require:

-   A mandatory Gitana-operated cloud service.
-   Real-time synchronization in every deployment.
-   A universal distributed scheduler or automatic cluster-wide load
    balancer.
-   Arbitrary concurrent writes to one mutable workspace.
-   Automatic migration of every agent's private internal reasoning or
    inaccessible runtime state.
-   A guarantee that an incompatible worker can execute a task.
-   A specific peer-to-peer discovery technology.
-   A particular database, message broker, push provider, or hosting
    platform.

DTC v1 defines extension points for these capabilities without requiring
them for the initial implementation.

------------------------------------------------------------------------

## 2. Product and architectural context

### 2.1 Gitana product boundary

Gitana is an independent, self-contained, repository-based,
worker-agnostic task execution unit. DTC must preserve this product
direction.

DTC extends Gitana's ability to coordinate tasks across environments. It
must not turn the core product into a cloud-dependent task service or
make one execution provider authoritative over Gitana's task model.

### 2.2 Build Branch relationship

Build Branch is the first intended consumer of DTC. It remains
responsible for its own task-oriented user experience, task package
handling, execution workflow, and Build Branch-specific integration with
repository providers and workers.

DTC is responsible for shared distributed concerns: canonical identity,
registration, synchronization contracts, coordination authority, handoff
semantics, execution continuity interfaces, and cross-environment
reconciliation.

Build Branch MUST consume DTC through documented contracts. It MUST NOT
privately redefine DTC task identity, lease semantics, event semantics,
or distributed ownership rules.

### 2.3 Relationship to plans and derived tasks

A task may originate independently or be derived from a plan, phase,
stage, or other higher-level work definition.

A derived task MUST preserve immutable provenance references to its
source, including available source identity and revision, phase/stage
identity, dependency relationships, and derivation record.
Synchronization MUST NOT sever or silently rewrite these relationships.

DTC coordinates the task and its executions; it does not own the
semantics of every plan format or replace the plan/task derivation
model.

### 2.4 Worker and agent agnosticism

DTC MUST NOT assume that the receiving environment has the same agent,
model, worker, runtime, or tool set as the originating environment.

A receiving worker's compatibility MUST be assessed against declared
task requirements and worker capabilities. If the receiving environment
cannot satisfy required capabilities, it MUST report the incompatibility
rather than silently weakening task requirements.

------------------------------------------------------------------------

## 3. Design principles

1.  **Repository-oriented, not device-bound.** A task's logical identity
    is independent of its originating device.
2.  **Contract-first.** Components communicate through explicit,
    versioned contracts.
3.  **Transport-independent.** Git, a coordination service, and
    peer-to-peer transport are replaceable transport/deployment choices.
4.  **Local resilience.** A device can retain durable local task and
    execution records while disconnected.
5.  **Explicit authority.** A device or worker cannot infer execution
    authority merely from possessing a task package.
6.  **Safe continuation.** Resumption requires state, artifact,
    workspace, and compatibility checks.
7.  **Auditable transitions.** Significant lifecycle and ownership
    changes are recorded as events.
8.  **Idempotent synchronization.** Re-delivery must not create
    duplicate logical effects.
9.  **Least privilege.** Read, synchronize, claim, execute, transfer,
    and administer are distinct permissions.
10. **No implicit cloud dependency.** A deployment may use
    repository-only synchronization for suitable use cases, while
    stronger coordination capabilities may require a coordination
    authority.
11. **Separation of concerns.** Task definition, execution attempt,
    participant identity, artifacts, and coordination authority are
    distinct concepts.
12. **Incremental implementation.** The v1 contracts must support a
    useful repository-backed first release and later stronger
    coordination.

------------------------------------------------------------------------

## 4. Terminology and core concepts

  -----------------------------------------------------------------------
  Term                                Definition
  ----------------------------------- -----------------------------------
  Task                                The logical unit of work with a
                                      stable identity and one or more
                                      immutable definition revisions.

  Task revision                       A particular version of the task
                                      definition and requirements.

  Task package                        The portable task definition plus
                                      referenced context and required
                                      input manifest.

  Execution                           A particular attempt to perform a
                                      task revision.

  Execution checkpoint                A durable, versioned record of
                                      recoverable execution progress.

  Participant                         An operator, device, agent, worker,
                                      or service participating in a task
                                      lifecycle.

  Device                              A registered execution or
                                      coordination environment.

  Operator                            A human or authorized controlling
                                      identity.

  Agent/worker                        An execution provider that performs
                                      work under a task's requirements.

  Handoff                             A controlled transfer of execution
                                      responsibility from one execution
                                      environment to another.

  Claim                               A request to obtain responsibility
                                      or execution authority for a task
                                      or execution.

  Lease                               A time-bounded grant of execution
                                      authority issued by the configured
                                      coordination authority.

  Fencing token                       A monotonically increasing
                                      authority generation used to reject
                                      writes from stale owners.

  Event                               An immutable record describing a
                                      significant task, execution, or
                                      coordination transition.

  Sync cursor                         A durable position from which a
                                      participant can resume event or
                                      record synchronization.

  Artifact                            A task or execution output,
                                      including patches, reports, logs,
                                      files, and manifests.

  Workspace                           A local or remote working
                                      environment used to manipulate
                                      repository content.

  Coordination authority              The configured authority that
                                      serializes claims, leases,
                                      handoffs, and fencing generations.

  Transport                           The mechanism that moves DTC
                                      records between participants or
                                      stores.

  Provenance                          Traceable information describing
                                      origin, derivation, authorship, and
                                      revision history.
  -----------------------------------------------------------------------

### 4.1 Identity separation

DTC MUST distinguish at least the following identifiers:

-   `task_id`: stable identity of the logical task.
-   `task_revision_id`: identity of an immutable task definition
    revision.
-   `execution_id`: identity of one execution attempt.
-   `execution_revision`: monotonically increasing revision of the
    execution record within its authority domain.
-   `device_id`: stable registered identity of a device installation or
    execution environment.
-   `operator_id`: identity of the controlling human or principal.
-   `agent_id`: identity of an agent or worker implementation/instance
    as defined by its provider.
-   `handoff_id`: identity of one handoff transaction.
-   `lease_id`: identity of one lease grant.
-   `event_id`: globally unique identity of an event.
-   `artifact_id`: identity of an artifact or immutable artifact object.
-   `workspace_id`: identity of a workspace instance or reconstructable
    workspace descriptor.

Identifiers MUST be opaque and globally unique within the DTC ecosystem.
UUIDs or an equivalent collision-resistant scheme SHOULD be used.
Human-readable task names, repository paths, branch names, and commit
hashes MUST NOT be used as the sole task identity.

A task retains its `task_id` across devices, executions, and task
revisions. Each execution attempt receives a new `execution_id`. A
handoff does not create a new logical task. A retry or fresh attempt
MUST create a new execution unless the operation is explicitly a
continuation of the same execution under a valid recovery protocol.

### 4.2 PIN identification

Where Gitana uses operator-to-application PIN identifiers, DTC MAY carry
a non-secret operator/application association identifier for routing or
user-facing identification. A PIN MUST NOT be treated as proof of
identity, an authentication credential, an authorization token, or a
substitute for cryptographic device/principal authentication. PIN values
MUST NOT be exposed in task events or ordinary synchronization logs
unless a separately approved security design explicitly permits it.

------------------------------------------------------------------------

## 5. Logical architecture and responsibility boundaries

DTC is a set of contracts and cooperating capabilities. A deployment MAY
combine responsibilities in one process or distribute them across
services.

### 5.1 Task registry and discovery

Responsibilities:

-   Register a task and its immutable revisions.
-   Index task metadata required for discovery.
-   Expose task availability and lifecycle summaries.
-   Preserve repository and plan provenance references.
-   Identify the location and integrity metadata of task packages and
    artifacts.
-   Support filtering by repository, status, assignment, capability, and
    participant authorization.

The registry is a discoverability mechanism. It is not automatically the
authoritative execution coordinator.

### 5.2 Synchronization engine

Responsibilities:

-   Exchange versioned DTC records and events.
-   Maintain durable sync cursors.
-   Acknowledge received records.
-   Retry transient failures.
-   Detect duplicate messages and events.
-   Validate versions, signatures/integrity metadata, and authorization.
-   Reconcile local and remote state.
-   Report partial synchronization and unresolved conflicts.

The synchronization engine MUST be transport-independent.

### 5.3 Coordination authority

Responsibilities:

-   Serialize task claims and execution ownership changes.
-   Issue and renew leases.
-   Advance fencing generations.
-   Accept or reject handoff transitions.
-   Enforce configured policy and authorization.
-   Provide an authoritative answer about current execution authority.

For deployments that need exclusive execution guarantees, these
operations MUST be performed by a coordination authority capable of
atomic serialization. A Git repository alone MUST NOT be assumed to
provide these guarantees unless a separate, proven atomic coordination
mechanism is implemented.

A deployment without a reachable coordination authority MAY support
discovery, package transfer, local preparation, and explicitly
non-exclusive work. It MUST NOT represent an offline claim as globally
exclusive or guaranteed.

### 5.4 Local device runtime

Each participating device is responsible for:

-   Durable local records and pending outbound operations.
-   Local execution and workspace management.
-   Local artifact staging.
-   Credential protection using platform-appropriate secure storage.
-   Local retry and reconnect handling.
-   Reporting device and worker capability information.
-   Refusing execution when required authority or compatibility checks
    fail.

### 5.5 Build Branch boundary

Build Branch owns task UX and Build Branch execution integration. DTC
owns shared distributed contracts and coordination semantics. Neither
component may assume that the other's internal storage format is a
public contract.

------------------------------------------------------------------------

## 6. Data model and record requirements

DTC v1 MUST define versioned schemas for the following record families.

### 6.1 Task definition record

A task definition record SHOULD include:

-   `task_id`
-   `task_revision_id`
-   schema and contract version
-   human-readable title and summary
-   task instructions and acceptance criteria
-   repository identity and canonical repository locator
-   target branch or ref, where applicable
-   expected base commit or source revision, where applicable
-   required inputs and referenced context
-   required worker capabilities
-   dependencies and prerequisite references
-   parent/child task relationships, where applicable
-   plan/phase/stage provenance, where applicable
-   creator and creation timestamp
-   content digest and integrity metadata
-   artifact and attachment manifest references

A task revision MUST be immutable after publication. Changes to the task
definition create a new revision. The task's current revision pointer
may advance through an authorized event.

### 6.2 Task package

A task package is the portable unit used to provision or reconstruct a
task. It MUST identify:

-   the task and task revision;
-   required instructions and acceptance criteria;
-   repository and base revision context;
-   dependency and provenance references;
-   required input files or immutable references;
-   artifact manifest;
-   capability requirements;
-   schema versions and integrity digests.

A task package MAY embed small required inputs or reference separately
stored immutable artifacts. It MUST NOT rely on an undocumented local
filesystem path on the originating device.

### 6.3 Execution record

An execution record SHOULD include:

-   `execution_id`
-   `task_id` and `task_revision_id`
-   execution status
-   execution attempt number or lineage reference
-   current participant and device references
-   worker/agent identity and capability snapshot
-   current lease reference and fencing generation, where applicable
-   execution record revision
-   start, update, suspension, and completion timestamps
-   current stage/checkpoint reference
-   repository base and observed workspace state
-   pending operation summary
-   latest artifact manifest
-   error and recovery classification
-   terminal result and acceptance status, when applicable

Execution records MUST distinguish the state of the logical task from
the state of an individual execution attempt.

### 6.4 Checkpoint record

A checkpoint MUST be immutable once published and SHOULD include:

-   checkpoint identity and sequence;
-   execution identity and parent checkpoint;
-   task revision;
-   checkpoint creation time;
-   completed and pending work summary;
-   completed stage identifiers;
-   decisions and externally relevant context;
-   unresolved issues and known risks;
-   repository commit/base information;
-   dirty-worktree or patch manifest, where applicable;
-   artifact references and digests;
-   required runtime/worker capabilities;
-   recovery instructions and validation requirements.

A checkpoint is a portable operational summary, not a guarantee that
hidden model state, ephemeral process memory, or provider-private
reasoning can be migrated. Continuation MUST rely on explicit recorded
context and reconstructable artifacts.

### 6.5 Participant record

A participant record SHOULD include:

-   participant type (`operator`, `device`, `agent`, `worker`, or
    `service`);
-   stable participant identifier;
-   authenticated principal reference;
-   declared capabilities and capability version;
-   registration and last-seen information;
-   trust/authorization status;
-   supported DTC and schema versions;
-   optional non-secret display metadata.

Presence information is advisory and MUST NOT independently grant
execution authority.

### 6.6 Artifact manifest

An artifact manifest MUST describe each artifact using:

-   `artifact_id`
-   content digest and algorithm
-   media type
-   size
-   logical role
-   creation time
-   producing execution/checkpoint
-   storage locator(s)
-   integrity and provenance metadata
-   sensitivity classification, where applicable

Artifact locators MUST be treated as untrusted until access is
authorized and content integrity is verified.

------------------------------------------------------------------------

## 7. Task and execution lifecycle

DTC MUST define distinct task and execution state machines.
Implementations MAY expose additional local or presentation states, but
MUST map them unambiguously to the canonical states.

### 7.1 Task lifecycle

Canonical task states:

1.  `DRAFT` --- locally being prepared; not discoverable by other
    participants unless explicitly shared.
2.  `REGISTERED` --- registered and discoverable to authorized
    participants.
3.  `READY` --- required definition and input validation has passed.
4.  `ASSIGNED` --- a responsible participant or execution target has
    been designated.
5.  `IN_PROGRESS` --- at least one authorized execution is active.
6.  `SUSPENDED` --- task progression is intentionally paused.
7.  `BLOCKED` --- progress cannot continue until a stated dependency or
    issue is resolved.
8.  `COMPLETED` --- task acceptance criteria have been satisfied and
    completion recorded.
9.  `FAILED` --- task has reached a terminal failure disposition.
10. `CANCELLED` --- task has been cancelled by an authorized principal.
11. `ARCHIVED` --- task is retained for history and is no longer active.

Not every state transition is valid. The state transition table MUST be
implemented and tested. In particular, `COMPLETED`, `FAILED`, and
`CANCELLED` MUST NOT be silently reopened. Reopening requires an
explicit authorized event and a documented policy; where new work is
required, creating a new task or revision is preferred.

### 7.2 Execution lifecycle

Canonical execution states:

-   `CREATED`
-   `QUEUED`
-   `CLAIM_PENDING`
-   `ACTIVE`
-   `CHECKPOINTING`
-   `SUSPENDED`
-   `HANDOFF_PENDING`
-   `RECOVERY_PENDING`
-   `RECOVERING`
-   `COMPLETED`
-   `FAILED`
-   `ABORTED`
-   `EXPIRED`

A task may have multiple historical executions, but only one execution
SHOULD hold exclusive authority for a given task/workspace scope unless
the task explicitly defines safe parallel work partitions.

### 7.3 State transition rules

Every canonical transition MUST:

-   identify the prior state and requested next state;
-   identify the actor and authenticated principal;
-   include a causation reference and correlation identifier where
    applicable;
-   include an expected record revision or equivalent concurrency
    precondition;
-   pass authorization and policy checks;
-   produce an immutable event;
-   update the materialized current state only after the transition is
    accepted.

Invalid transitions MUST be rejected with a machine-readable reason.
Implementations MUST NOT silently coerce invalid transitions into a
different state.

### 7.4 Task state versus execution state

Task status is a summary of the logical work. Execution status describes
one attempt. For example, a task may be `IN_PROGRESS` while one
execution is `SUSPENDED` and a later execution is `ACTIVE` during a
controlled recovery sequence. The implementation MUST define how task
summary state is derived from its executions and policy.

------------------------------------------------------------------------

## 8. Event model

DTC MUST use an event model for significant lifecycle and coordination
changes. Events provide an auditable history and a synchronization unit.
A materialized state record MAY be maintained for efficient reads.

### 8.1 Required event envelope

Each event MUST contain, at minimum:

-   `event_id`
-   event type and schema version
-   `task_id`
-   optional `execution_id`
-   event sequence or authority revision
-   event creation timestamp
-   authenticated actor/principal reference
-   originating device/participant reference
-   correlation ID
-   causation ID, where applicable
-   expected prior revision or concurrency precondition
-   payload
-   integrity metadata

Event timestamps are useful for audit and display, but MUST NOT be the
sole mechanism for ordering conflicting state changes. Authority
sequence/revision and accepted transition order take precedence.

### 8.2 Initial event catalogue

The following event names establish the v1 vocabulary. Implementations
MAY add namespaced events.

**Task events** - `TASK_CREATED` - `TASK_REVISION_PUBLISHED` -
`TASK_REGISTERED` - `TASK_METADATA_UPDATED` - `TASK_ASSIGNED` -
`TASK_BLOCKED` - `TASK_UNBLOCKED` - `TASK_SUSPENDED` -
`TASK_COMPLETED` - `TASK_FAILED` - `TASK_CANCELLED` - `TASK_ARCHIVED`

**Execution events** - `EXECUTION_CREATED` - `EXECUTION_QUEUED` -
`EXECUTION_CLAIM_REQUESTED` - `EXECUTION_CLAIM_GRANTED` -
`EXECUTION_STARTED` - `EXECUTION_CHECKPOINT_CREATED` -
`EXECUTION_SUSPENDED` - `EXECUTION_RESUMED` -
`EXECUTION_RECOVERY_STARTED` - `EXECUTION_TRANSFER_REQUESTED` -
`EXECUTION_TRANSFER_ACCEPTED` - `EXECUTION_TRANSFER_COMMITTED` -
`EXECUTION_COMPLETED` - `EXECUTION_FAILED` - `EXECUTION_ABORTED` -
`EXECUTION_LEASE_RENEWED` - `EXECUTION_LEASE_EXPIRED` -
`EXECUTION_AUTHORITY_REVOKED`

**Synchronization and artifact events** - `ARTIFACT_PUBLISHED` -
`ARTIFACT_VERIFIED` - `SYNC_BATCH_CREATED` - `SYNC_BATCH_ACKNOWLEDGED` -
`SYNC_CONFLICT_DETECTED` - `SYNC_RECONCILIATION_COMPLETED` -
`PARTICIPANT_REGISTERED` - `PARTICIPANT_REVOKED`

Events MUST be immutable. Corrections MUST be represented by
compensating or superseding events, not by rewriting accepted history.

### 8.3 Delivery and idempotency

The synchronization protocol MUST assume at-least-once delivery unless a
transport provides stronger guarantees. Consumers MUST deduplicate by
`event_id` and make event application idempotent.

A duplicate event MUST NOT repeat side effects such as creating a second
execution, accepting a second handoff, or publishing duplicate
artifacts.

Event ordering MUST be enforced within the relevant authority scope.
Events from disconnected devices MUST NOT be accepted as authoritative
state transitions merely because their timestamps are later.

------------------------------------------------------------------------

## 9. Synchronization protocol

### 9.1 Protocol independence

The DTC synchronization protocol MUST be independent of transport. A
transport adapter moves protocol records; it does not redefine their
meaning.

Supported or anticipated transports include:

-   Git repository synchronization;
-   authenticated HTTPS/API transport;
-   push notification as a wake-up signal followed by authenticated
    synchronization;
-   peer-to-peer transfer;
-   local export/import packages;
-   future transport adapters.

A notification MUST NOT be treated as the authoritative task or event
payload. The receiving participant must retrieve and validate the
relevant records.

### 9.2 Synchronization units

The protocol MUST support synchronization of:

1.  Task definitions and revisions.
2.  Task registry metadata.
3.  Events and materialized state revisions.
4.  Execution records and checkpoints.
5.  Artifact manifests and artifact content.
6.  Participant and capability metadata, subject to privacy policy.
7.  Coordination records that the participant is authorized to observe.

### 9.3 Synchronization cycle

A conforming synchronization cycle SHOULD follow this sequence:

1.  Authenticate the participant and establish its DTC protocol
    capabilities.
2.  Exchange supported schema and protocol versions.
3.  Exchange durable cursors and synchronization scope.
4.  Request records/events after the known cursor or revision.
5.  Validate authorization, schema, integrity, and dependencies.
6.  Deduplicate and stage incoming records.
7.  Apply valid records in authority order.
8.  Identify missing dependencies, gaps, or conflicts.
9.  Request missing records or artifacts.
10. Persist the new cursor only after the corresponding records are
    durably accepted.
11. Acknowledge accepted batches and report rejected or deferred items.
12. Queue local outbound records durably and retry until acknowledged or
    explicitly dead-lettered.

A cursor MUST NOT advance past an unprocessed required record. Partial
success MUST be represented explicitly.

### 9.4 Triggers

Implementations SHOULD support synchronization on:

-   application launch or foreground entry;
-   explicit user refresh;
-   task creation or publication;
-   accepted state transition;
-   handoff initiation or acceptance;
-   network reconnection;
-   relevant push notification;
-   configurable periodic background work, subject to platform
    constraints.

The implementation MUST NOT assume Android background execution is
continuous or guaranteed. Durable work queues and restart reconciliation
are required.

### 9.5 Offline operation

While offline, a participant MAY:

-   view locally cached authorized task data;
-   prepare a task package;
-   create local notes and checkpoints;
-   stage artifacts;
-   queue non-authoritative metadata changes;
-   perform work under an existing, still-valid lease if policy permits.

While offline, a participant MUST NOT claim globally exclusive execution
authority unless it already holds a valid lease and the lease has not
expired under the authority's defined clock policy.

Offline changes MUST be marked as pending/unconfirmed until reconciled.
The UI MUST distinguish local changes from accepted authoritative state.

### 9.6 Conflict classification

Conflicts MUST be classified rather than resolved by one universal
last-write-wins rule.

At minimum:

-   immutable task definition revision conflict;
-   task metadata conflict;
-   execution state conflict;
-   ownership/lease conflict;
-   artifact conflict;
-   workspace/base-commit divergence;
-   missing dependency or event gap;
-   authorization or revocation conflict.

Immutable records with the same identity but different content digests
MUST be treated as integrity conflicts and rejected pending
investigation.

For mutable metadata, a field-level merge MAY be used only where fields
are explicitly designated mergeable. Execution state, leases, fencing
generations, and handoff transitions require authority-validated
serialization.

### 9.7 Reconciliation

Reconciliation MUST compare local state with accepted authoritative
revisions and pending local operations. It MUST:

-   preserve local pending data;
-   identify accepted, rejected, duplicated, stale, and unresolved
    operations;
-   avoid silently discarding artifacts or checkpoints;
-   provide a deterministic outcome or explicit conflict state;
-   record the reconciliation result;
-   allow safe retry after process termination.

------------------------------------------------------------------------

## 10. Ownership, claims, leases, and fencing

### 10.1 Ownership concepts

DTC MUST distinguish:

-   **Task responsibility:** who is responsible for progressing the
    logical task.
-   **Execution authority:** which execution participant may perform
    authoritative mutations within a defined scope.
-   **Operator authority:** which authenticated principal may direct or
    approve actions.
-   **Workspace access:** which participants may read or modify a
    workspace or artifact set.

These may be held by different identities.

### 10.2 Claim protocol

A claim is a request, not proof of ownership.

A successful exclusive claim MUST be serialized by the coordination
authority and produce:

-   a unique `lease_id`;
-   the granted participant/device and execution scope;
-   lease issue and expiry information;
-   a monotonically increasing fencing token;
-   the authority revision;
-   permitted operations and policy constraints.

The coordination authority MUST reject a conflicting exclusive claim
while a valid exclusive lease exists, unless an authorized
takeover/revocation procedure is used.

### 10.3 Lease lifecycle

Leases MUST be time-bounded. Implementations MUST define renewal,
expiry, revocation, and clock-skew handling.

A participant MUST stop performing authoritative writes when it knows
its lease has expired or been revoked. A participant that cannot confirm
lease validity MUST follow a fail-safe policy and MUST NOT assume
continued authority.

The v1 implementation profile SHOULD use conservative lease durations
and renewal intervals selected through implementation testing. This
specification intentionally does not hard-code numeric values; those
values depend on transport latency, background scheduling, and
deployment characteristics.

### 10.4 Fencing tokens

Every authority-sensitive mutation MUST carry the current fencing token
or an equivalent authority generation. The receiver or storage boundary
MUST reject mutations bearing a token older than the latest accepted
generation.

Fencing protects against a disconnected or delayed former owner writing
after a takeover. A lease without enforcement of fencing at the mutation
boundary is insufficient for strong exclusive execution guarantees.

### 10.5 Repository-only mode

A repository-only deployment MAY provide task publication, discovery,
history, package transfer, and manual coordination.

It MUST clearly identify that exclusive distributed claims and leases
are unavailable unless a separate atomic coordination mechanism is
present. A Git branch or lock file MUST NOT be represented as a safe
distributed lease without a proven atomic compare-and-set and fencing
design.

------------------------------------------------------------------------

## 11. Handoff and takeover protocol

### 11.1 Handoff definition

A handoff transfers responsibility for continuing an execution. It is
not merely a copy of the task package or a change to an assignee label.

### 11.2 Voluntary handoff

A voluntary handoff SHOULD follow these steps:

1.  Source participant requests handoff and identifies the intended
    target or eligible target class.
2.  Source execution enters `HANDOFF_PENDING`; new work is paused or
    constrained according to policy.
3.  Source creates a checkpoint and publishes all required artifacts.
4.  Source publishes a handoff manifest containing task/execution
    identity, task revision, checkpoint, repository state, artifact
    digests, required capabilities, and known unresolved work.
5.  Target authenticates, verifies authorization, validates
    compatibility, obtains required artifacts, and reconstructs or
    validates its workspace.
6.  Target explicitly accepts the handoff.
7.  Coordination authority atomically advances execution authority and
    fencing generation, invalidating the former lease.
8.  Target obtains the new lease and confirms readiness.
9.  Handoff is committed and recorded.
10. Source becomes read-only for the transferred execution, except for
    permitted audit or cleanup operations.

The implementation MUST define failure handling at every step. A handoff
MUST NOT leave both source and target with valid exclusive authority.

### 11.3 Handoff failure

If the target rejects or cannot complete the handoff before authority
transfer, the source MAY resume only if its lease remains valid and the
coordination authority confirms it remains the owner.

If authority has already transferred, the source MUST NOT resume
authoritative execution. Recovery must proceed through a new authorized
claim or handoff.

### 11.4 Takeover after failure

A takeover after device or agent failure is distinct from a voluntary
handoff. It requires:

-   lease expiry or explicit revocation;
-   a new fencing generation;
-   validation of the latest accepted checkpoint and artifact set;
-   workspace integrity checks;
-   a new execution participant authorization;
-   a recovery event and audit trail.

The system MUST NOT infer failure solely from missing presence signals.

------------------------------------------------------------------------

## 12. Execution continuity and recovery

### 12.1 Continuity requirements

A receiving environment MUST be able to determine whether it can safely
continue an execution. It MUST validate:

-   task and task revision;
-   execution identity and current state;
-   latest accepted checkpoint;
-   required context and input availability;
-   artifact integrity and completeness;
-   repository identity and expected base revision;
-   workspace state or reconstruction instructions;
-   worker capability compatibility;
-   current execution authority and fencing token.

### 12.2 Checkpoint policy

Checkpoints SHOULD be created at meaningful boundaries, including:

-   completion of a task stage;
-   before a handoff;
-   before risky or irreversible operations;
-   after significant artifact production;
-   before suspension or planned shutdown;
-   after recovery milestones.

The system SHOULD support both automatic and explicit checkpoints.
Checkpoint creation MUST be durable before the corresponding handoff or
suspension is considered complete.

### 12.3 Agent replacement

DTC MUST separate execution identity from agent identity. A compatible
replacement agent MAY continue the same execution when the execution
state and policy permit it.

The replacement agent MUST receive an explicit continuation package
containing the recorded context, task requirements, checkpoint,
artifacts, and recovery instructions. It MUST NOT be assumed to inherit
provider-private memory or hidden runtime state.

If the replacement cannot satisfy required capabilities, continuation
MUST be blocked or explicitly downgraded through an authorized task
revision/policy change. Silent capability substitution is prohibited.

### 12.4 Fresh execution versus continuation

A continuation preserves the existing `execution_id` and references the
accepted checkpoint lineage. A fresh retry creates a new `execution_id`
and references the prior execution as its predecessor or recovery
source.

The system MUST make this distinction visible in records and reports.

------------------------------------------------------------------------

## 13. Repository, workspace, and artifact integrity

### 13.1 Repository identity

Repository references MUST use a canonical repository identity
independent of a device-local clone path. The record SHOULD include
provider identity, owner/namespace, repository name, canonical remote
identity, and visibility/access metadata as appropriate.

Credentials MUST NOT be embedded in repository URLs, task packages,
events, or artifact manifests.

### 13.2 Base revision and workspace state

For repository-based tasks, the execution record and checkpoint MUST
identify the relevant base commit or immutable source revision.

A receiving environment MUST verify that the repository and expected
base revision are available. If the target branch has diverged, the
system MUST identify the divergence and require an explicit
reconciliation strategy.

A local working directory MUST NOT be presumed portable. Workspace
reconstruction must be based on repository state, patches, artifact
manifests, and explicit setup instructions.

### 13.3 Uncommitted changes

Uncommitted changes MUST be represented by a portable patch or
equivalent content-addressed artifact when they are required for
continuation. The manifest MUST record the base revision and integrity
digest.

If a complete, applicable patch cannot be produced, the handoff MUST be
marked incomplete and MUST NOT be represented as a fully recoverable
transfer.

### 13.4 Artifact transfer

Artifact transfer MUST support integrity verification, resumable
transfer where practical, and authorization checks. Large artifacts MAY
be stored outside Git, provided their immutable references and integrity
metadata are available through the task package or manifest.

The system MUST distinguish artifact metadata synchronization from
artifact byte transfer. A task may be discoverable before every large
artifact has been downloaded, but it MUST be marked not ready for
continuation until required artifacts are verified.

### 13.5 Workspace isolation

Independent executions SHOULD use isolated workspaces or equivalent
isolation boundaries. Concurrent tasks MUST NOT unintentionally mutate
the same working tree. Shared workspace use requires explicit
coordination and locking/isolation policy beyond task-level ownership.

------------------------------------------------------------------------

## 14. Identity, security, and trust boundaries

### 14.1 Authentication

Every participant performing protected operations MUST authenticate
through a supported identity mechanism. Device identity and operator
identity SHOULD be separately represented. Agent identity MUST be
associated with an authenticated execution principal or trusted runtime
boundary.

A repository access token is not automatically proof of operator
identity or permission to claim every task.

### 14.2 Authorization

DTC MUST distinguish at least these permissions:

-   discover task;
-   read task definition;
-   read execution state;
-   read/download artifacts;
-   publish task revision;
-   create execution;
-   request claim;
-   grant or accept handoff;
-   renew or release lease;
-   publish checkpoint;
-   mutate execution state;
-   cancel or archive task;
-   administer participants and policy.

Authorization MUST be checked at the operation boundary, not only in the
UI.

### 14.3 Credential handling

Credentials MUST be kept out of task definitions, event payloads, logs,
exported packages, and ordinary artifact manifests. Device-local secrets
SHOULD be stored using platform-provided secure storage.

A receiving device MUST obtain its own authorized credentials. Handoff
MUST NOT transfer the source device's raw credentials.

### 14.4 Repository visibility

DTC MUST NOT assume repositories are public or private. It must support
repository visibility and access as provider-specific attributes while
keeping task coordination contracts independent of repository provider.

### 14.5 Integrity and untrusted data

All synchronized records and artifacts MUST be treated as untrusted
until schema, authorization, and integrity checks pass. Content digests
MUST be verified after transfer. Where the deployment supports signed
records, signature verification SHOULD be used for high-trust
operations.

### 14.6 Revocation

Revoked devices, operators, agents, or credentials MUST lose the
relevant permissions. Revocation MUST prevent new claims and protected
mutations. The coordination authority MUST support lease revocation or
expiry handling for revoked execution participants.

### 14.7 Privacy

Presence and participant metadata SHOULD be minimized. A deployment MUST
define who can see task existence, participant presence, execution
details, and artifacts. Repository read access MUST NOT automatically
imply unrestricted access to all DTC metadata if the deployment requires
finer-grained controls.

------------------------------------------------------------------------

## 15. Compatibility and schema evolution

### 15.1 Versioned contracts

Every task, event, execution, checkpoint, artifact manifest, and
synchronization envelope MUST declare its schema version.

The protocol MUST define:

-   supported version negotiation;
-   backward/forward compatibility policy;
-   required versus optional fields;
-   unknown-field handling;
-   deprecation policy;
-   migration rules;
-   unsupported-version behaviour.

### 15.2 Safe incompatibility handling

A participant that cannot safely interpret a required schema MUST reject
or quarantine the record with a machine-readable compatibility error. It
MUST NOT silently discard required fields or reinterpret them using
defaults that alter task meaning.

### 15.3 Capability negotiation

Devices and workers SHOULD declare capabilities using versioned
capability identifiers. A task's required capabilities MUST be checked
before claim acceptance or execution start.

Capability declarations are claims, not proof that a worker is safe or
trustworthy. Trust policy and capability verification remain separate
concerns.

------------------------------------------------------------------------

## 16. Deployment and transport profiles

DTC v1 defines profiles rather than mandating one deployment topology.

### 16.1 Profile A --- Repository-backed coordination

Uses the repository as the primary durable exchange location for task
definitions, events, checkpoints, and artifacts where suitable.

Suitable for: - personal multi-device workflows; - manual or scheduled
synchronization; - auditable task packages; - environments where a
central service is undesirable.

Limitations: - no inherent real-time presence; - no guaranteed atomic
exclusive claim unless a separate coordination primitive exists; -
synchronization latency depends on repository access and client
activity.

### 16.2 Profile B --- Repository plus coordination service

Uses repository storage for durable task content and artifacts, with an
optional service for registry, presence, leases, handoffs, and event
propagation.

Suitable for: - reliable multi-device handoff; - team workflows; -
exclusive execution coordination; - push-assisted discovery.

The service MUST remain an implementation of DTC contracts and MUST NOT
become the only location from which task content can be recovered.

### 16.3 Profile C --- Peer-to-peer or direct transfer

Uses direct device communication for transfer, potentially with
repository storage for durable records.

Suitable for: - local networks; - paired-device transfer; - temporary
connectivity.

Limitations: - remote discovery and availability; - NAT/firewall
traversal; - offline target devices; - durable coordination authority.

Peer-to-peer transport does not remove the need for authenticated
identity, authorization, durable records, and ownership serialization.

### 16.4 Profile D --- Export/import

Uses a portable task package and artifact bundle for manual movement
between environments.

Suitable for: - restricted environments; - disconnected workflows; -
initial interoperability testing.

Import MUST validate package version, identity, provenance, and digests.
Importing a package MUST NOT automatically grant execution authority.

### 16.5 Coexistence

These profiles are not mutually exclusive. An implementation MAY use
repository-backed synchronization for durable content, a service for
exclusive coordination, and peer-to-peer transfer for large artifacts.
The protocol semantics remain consistent across transports.

------------------------------------------------------------------------

## 17. User experience requirements

DTC does not prescribe a complete screen design, but any integrated
Gitana application MUST communicate the distributed state accurately.

The user experience SHOULD provide:

-   a unified task list with local and remote task indicators;
-   repository and provenance context;
-   task readiness and compatibility status;
-   current responsible operator/device/agent where authorized;
-   execution state and latest checkpoint;
-   synchronization state and last successful synchronization;
-   pending outbound changes;
-   handoff request, target selection, acceptance, and outcome;
-   clear warnings for expired leases, stale state, conflicts, missing
    artifacts, and incompatible workers;
-   explicit distinction between locally pending and authoritatively
    accepted operations;
-   recovery and retry actions with meaningful explanations.

The UI MUST NOT imply that a task is exclusively claimed, transferred,
synchronized, or safely resumable until the relevant protocol operation
has succeeded.

Notifications MAY prompt the user to open the application or refresh.
Notifications MUST NOT be the sole durable record of a task transition.

------------------------------------------------------------------------

## 18. Reliability, failure handling, and observability

### 18.1 Required failure classes

Implementations MUST distinguish at least:

-   authentication failure;
-   authorization denial;
-   transport unavailable;
-   remote service unavailable;
-   schema incompatibility;
-   integrity failure;
-   event gap;
-   duplicate event;
-   stale revision;
-   lease expired;
-   lease revoked;
-   fencing rejection;
-   artifact missing;
-   artifact digest mismatch;
-   repository unavailable;
-   repository divergence;
-   workspace reconstruction failure;
-   worker capability mismatch;
-   handoff rejected or timed out;
-   reconciliation conflict.

### 18.2 Durable queues

Outbound operations that must survive process termination MUST be stored
durably before being reported as queued. Retry state, attempt count,
next eligible retry, and terminal failure reason SHOULD be recorded.

Retries MUST use bounded backoff and MUST be safe under duplicate
delivery. Permanent failures MUST be surfaced rather than retried
indefinitely without explanation.

### 18.3 Diagnostics

A DTC diagnostic record SHOULD expose:

-   participant and protocol version;
-   last successful sync time;
-   current cursor and pending cursor;
-   pending outbound/inbound counts;
-   last failure category and safe diagnostic detail;
-   task/execution authority summary;
-   lease expiry and fencing generation where authorized;
-   artifact transfer status;
-   unresolved reconciliation items.

Secrets, raw credentials, private prompt content, and sensitive artifact
content MUST NOT be written to ordinary diagnostic logs.

### 18.4 Auditability

Task creation, revision publication, claims, lease
grants/renewals/revocations, handoffs, execution transitions, artifact
publication, authorization changes, and administrative overrides MUST be
auditable.

Audit history SHOULD be append-only. Retention and export policy must be
configurable for the deployment.

------------------------------------------------------------------------

## 19. Operational and non-functional requirements

DTC implementations MUST address:

-   **Durability:** accepted records and queued operations survive
    application restart.
-   **Integrity:** synchronized content is verified against declared
    digests.
-   **Idempotency:** duplicate delivery does not duplicate effects.
-   **Recoverability:** incomplete synchronization can resume without
    losing accepted data.
-   **Availability:** local task records remain inspectable during
    remote outages, subject to authorization and cache policy.
-   **Scalability:** registry and event access can be paginated and
    scoped; large artifacts are not embedded in event payloads.
-   **Efficiency:** synchronization transfers deltas and missing content
    rather than repeatedly transferring complete task histories.
-   **Portability:** task packages do not depend on device-local paths
    or a single worker runtime.
-   **Maintainability:** schemas and transport adapters are
    independently testable.
-   **Security:** all protected operations are authenticated and
    authorized.
-   **Observability:** synchronization and coordination failures have
    machine-readable classifications.
-   **Android lifecycle resilience:** background execution is treated as
    opportunistic; restart recovery is mandatory.

Numeric performance and scale targets MUST be established during
implementation planning and validated against the intended deployment
profile. This architecture specification does not invent latency,
throughput, or retention guarantees without a measured target
environment.

------------------------------------------------------------------------

## 20. Implementation phases

The phases below define an implementation sequence. Each phase should be
decomposed into independently executable tasks with explicit inputs,
outputs, dependencies, tests, and acceptance criteria.

### Phase 0 --- Contract and boundary foundation

Deliverables: - DTC terminology and identity registry; - task, revision,
execution, checkpoint, participant, artifact, and event schemas; -
canonical lifecycle state machines and transition rules; - protocol
versioning and compatibility policy; - ownership boundary between DTC
and Build Branch; - threat model and trust-boundary review.

Exit criteria: - identifiers are unambiguous and stable; - task and
execution state are separate; - required records are versioned; -
transition rules are testable; - Build Branch integration boundaries are
documented.

### Phase 1 --- Local durable task registry and repository-backed exchange

Deliverables: - local durable registry; - task package publication and
import; - repository-backed discovery and refresh; - event and artifact
manifests; - durable sync cursors and outbound queue; - duplicate
detection and integrity verification; - restart reconciliation.

Exit criteria: - a task created on Device A can be published and
discovered by Device B; - Device B can validate and import the task
package; - synchronization survives app restart and intermittent
connectivity; - pending and accepted state are distinguishable; -
repository credentials are not embedded in task data; - no unsupported
claim of exclusive execution is displayed.

### Phase 2 --- Execution continuity and artifact recovery

Deliverables: - execution records and checkpoint contracts; - checkpoint
creation and retrieval; - portable patch/artifact manifests; -
repository base and workspace validation; - workspace reconstruction
workflow; - continuation versus fresh-retry semantics; - agent
capability compatibility checks.

Exit criteria: - a receiving environment can reconstruct a task's
required context and artifacts; - incomplete or invalid artifact
transfer blocks safe continuation; - a checkpoint can be used to
continue under a compatible replacement worker; - execution lineage
remains auditable.

### Phase 3 --- Coordination authority, claims, leases, and handoff

Deliverables: - coordination authority interface; - atomic claim and
lease operations; - fencing token enforcement; - voluntary handoff
protocol; - lease expiry, revocation, and takeover; - conflict and
stale-owner rejection tests.

Exit criteria: - two devices cannot both hold valid exclusive authority
for the same exclusive scope; - stale fencing tokens are rejected at the
mutation boundary; - handoff has a single committed owner; - failure at
every handoff step has a deterministic recovery path.

### Phase 4 --- Multi-participant coordination and optional service profile

Deliverables: - optional coordination service adapter; - participant
registration and revocation; - presence and notification integration; -
operator/device/agent identity separation; - policy and access-control
integration; - multi-agent and multi-operator coordination rules.

Exit criteria: - presence is not mistaken for authority; - operator,
device, and agent identities remain distinct; - revocation blocks new
protected operations; - service deployment remains replaceable and
contract-compliant.

### Phase 5 --- Hardening, interoperability, and advanced distribution

Deliverables: - peer-to-peer and export/import adapters where
justified; - load and resilience testing; - schema migration tooling; -
audit export and diagnostic UX; - disaster recovery and retention
policies; - interoperability tests across independent implementations.

Exit criteria: - supported deployment profiles pass conformance tests; -
recovery works after device, app, network, and service interruptions; -
schema incompatibility fails safely; - security and performance
objectives are measured and documented.

------------------------------------------------------------------------

## 21. Conformance and acceptance test catalogue

A DTC implementation MUST provide automated tests for the following
scenarios. The exact test harness may vary, but the observable outcomes
are mandatory.

### Identity and provenance

1.  A task retains the same `task_id` when synchronized to another
    device.
2.  A task revision receives a distinct immutable revision identity.
3.  A new execution attempt receives a new `execution_id`.
4.  A handoff preserves task and execution identity.
5.  Plan/phase/stage provenance survives export, import, and handoff.

### Synchronization

6.  A task published on Device A becomes discoverable to an authorized
    Device B after synchronization.
7.  Duplicate event delivery does not duplicate state transitions.
8.  A process restart resumes incomplete synchronization from a durable
    cursor.
9.  A missing event or artifact is detected and retrieved or reported.
10. Partial synchronization does not falsely mark a task ready.
11. An unauthorized participant cannot discover or retrieve protected
    task data.
12. A schema-incompatible participant rejects required records safely.

### Offline and conflict handling

13. Local offline changes remain durable and visibly pending.
14. Reconnection reconciles pending changes without silently discarding
    them.
15. A stale execution update cannot overwrite a newer authoritative
    state.
16. Immutable records with mismatched digests are rejected.
17. Conflicting metadata is classified and handled according to field
    policy.

### Ownership and handoff

18. Two devices cannot obtain simultaneous exclusive leases for the same
    scope.
19. An expired or revoked lease cannot authorize a new mutation.
20. A stale fencing token is rejected.
21. A voluntary handoff cannot commit before required checkpoint and
    artifact validation.
22. A failed handoff leaves exactly one valid authority or no active
    authority.
23. A former owner cannot resume after a successful transfer.
24. Takeover after lease expiry advances the fencing generation.

### Execution continuity

25. A receiver can reconstruct a workspace from repository base plus
    declared artifacts.
26. Missing required artifacts block continuation.
27. A compatible replacement agent can continue from an explicit
    checkpoint.
28. An incompatible agent is rejected or requires an authorized change
    to requirements.
29. Continuation and fresh retry produce distinguishable execution
    lineage.
30. Uncommitted required changes are represented by verified portable
    artifacts.

### Security and operations

31. Raw credentials are absent from task packages, events, manifests,
    and logs.
32. Revoked participants cannot perform protected operations.
33. Operator, device, and agent identities remain separately
    represented.
34. Diagnostic output identifies failure classes without exposing
    secrets.
35. Accepted records and pending operations survive application
    termination.

------------------------------------------------------------------------

## 22. Architectural decisions and implementation-time resolutions

This v1 specification intentionally establishes required behaviour
without prematurely choosing infrastructure. The following decisions
remain deployment or implementation choices and MUST be resolved before
the affected implementation phase begins.

  -----------------------------------------------------------------------
  Decision                            Required resolution
  ----------------------------------- -----------------------------------
  Registry storage                    Select local and shared registry
                                      persistence for each deployment
                                      profile.

  Coordination authority              Select implementation and atomicity
                                      guarantees for exclusive claims and
                                      leases.

  Repository record layout            Define canonical paths, branch
                                      strategy, retention, and access
                                      rules.

  Event persistence                   Select event storage, sequencing
                                      scope, and compaction/snapshot
                                      strategy.

  Transport adapters                  Select initial Git/API/export
                                      transports and their supported
                                      capabilities.

  Lease parameters                    Set durations, renewal policy,
                                      clock-skew tolerance, and expiry
                                      behaviour through testing.

  Artifact storage                    Select repository, object storage,
                                      or hybrid strategy and size limits.

  Cryptographic integrity             Select digest algorithms, signing
                                      requirements, and key lifecycle.

  Identity provider                   Define principal authentication and
                                      device registration for each
                                      deployment profile.

  Retention                           Define event, checkpoint, artifact,
                                      and diagnostic retention.

  Performance objectives              Establish measurable latency,
                                      throughput, scale, and recovery
                                      targets.

  Android scheduling                  Select durable work scheduling and
                                      foreground/user-initiated behaviour
                                      consistent with platform limits.
  -----------------------------------------------------------------------

These decisions MUST NOT be used to defer the normative requirements for
identity separation, idempotency, safe authority transfer, artifact
integrity, and restart recovery.

------------------------------------------------------------------------

## 23. Risks and mitigations

  -----------------------------------------------------------------------
  Risk                                Mitigation
  ----------------------------------- -----------------------------------
  Git treated as a lock/lease service Require an explicit atomic
                                      coordination authority for
                                      exclusive claims.

  Split-brain execution               Use leases plus fencing enforced at
                                      mutation boundaries.

  Lost local work                     Durable queues, immutable
                                      checkpoints, and verified artifact
                                      manifests.

  Incomplete handoff                  Prepare/validate/accept/commit
                                      sequence with explicit recovery
                                      paths.

  Stale device overwrites             Authority revisions, fencing,
                                      expected-version checks, and
                                      reconciliation.

  Worker incompatibility              Capability negotiation and explicit
                                      compatibility validation.

  Task context lost during plan       Immutable source provenance and
  derivation                          dependency references.

  Credential leakage                  Per-device authentication and
                                      secret-free task/event records.

  Cloud lock-in                       Transport and coordination provider
                                      interfaces with portable records.

  Unrecoverable workspace             Repository base identification and
                                      portable patch/artifact
                                      representation.

  Schema drift                        Version negotiation, migration
                                      policy, and safe rejection.

  Misleading UI state                 Distinguish local pending,
                                      synchronized, claimed, leased,
                                      transferred, and recoverable
                                      states.
  -----------------------------------------------------------------------

------------------------------------------------------------------------

## 24. Final architectural position

Gitana Distributed Task Coordination is the shared distributed
capability that allows Gitana tasks to move across devices and execution
environments while preserving their identity, provenance, state,
artifacts, and authority boundaries.

It is not merely a synchronization utility, remote task list, or Build
Branch extension.

The architectural separation is:

-   **Gitana task model:** defines what the task is.
-   **Build Branch:** provides the task-oriented execution and
    management experience.
-   **DTC:** coordinates the task and its execution across environments.
-   **Transport adapters:** move DTC records and artifacts.
-   **Repository systems:** provide versioned source and durable
    repository artifacts.
-   **Workers and agents:** perform task execution under declared
    capabilities and granted authority.

The first implementation should establish portable task registration and
repository-backed discovery, then execution continuity, and finally
exclusive distributed coordination with leases, fencing, and handoff.

The result should remain useful in a single-device deployment, become
more capable when multiple devices are connected, and support future
services and workers without surrendering Gitana's self-contained,
repository-based, worker-agnostic product direction.

------------------------------------------------------------------------

## Appendix A --- Minimum conceptual object relationships

``` text
Task
 ├── Task Revision(s)
 ├── Provenance
 │    └── Source Plan / Phase / Stage
 ├── Dependencies
 ├── Task Package(s)
 ├── Event History
 └── Execution(s)
      ├── Participant(s)
      │    ├── Operator
      │    ├── Device
      │    └── Agent / Worker
      ├── Lease / Fencing Generation
      ├── Checkpoint(s)
      ├── Workspace Reference(s)
      ├── Artifact Manifest(s)
      └── Handoff Transaction(s)
```

## Appendix B --- Minimum handoff manifest

A handoff manifest SHOULD contain:

``` yaml
handoff_id: "<unique-id>"
task_id: "<stable-task-id>"
task_revision_id: "<immutable-task-revision>"
execution_id: "<existing-execution-id>"
source_participant_id: "<source-participant>"
target_participant_id: "<target-or-eligible-target>"
checkpoint_id: "<latest-accepted-checkpoint>"
repository:
  canonical_id: "<repository-identity>"
  base_commit: "<immutable-commit>"
  target_ref: "<branch-or-ref>"
workspace:
  workspace_id: "<workspace-identity>"
  patch_artifact_ids: []
artifacts:
  required: []
  optional: []
requirements:
  capability_ids: []
  dtc_protocol_version: "<supported-version>"
  schema_versions: {}
unresolved_work:
  completed: []
  pending: []
  blockers: []
integrity:
  manifest_digest: "<digest>"
  digest_algorithm: "<algorithm>"
```

The manifest is a conceptual contract example, not a final serialization
schema. Exact field types, nullability, canonicalization, and signature
rules must be defined in the schema package.

## Appendix C --- Initial glossary of critical distinctions

-   **Discovery is not authorization.** Seeing a task does not grant
    permission to claim or execute it.
-   **Claim is not lease.** A request to take responsibility does not
    grant exclusive authority until accepted by the coordination
    authority.
-   **Lease is not fencing.** A lease must be paired with enforcement
    that rejects stale authority generations.
-   **Task sync is not execution sync.** A task definition alone does
    not contain all state needed to continue work.
-   **Checkpoint is not hidden runtime migration.** A checkpoint
    captures explicit, durable, reconstructable continuation context.
-   **Handoff is not copying.** A handoff is a coordinated transfer of
    execution responsibility and authority.
-   **Presence is not authority.** A device appearing online does not
    prove it owns a task.
-   **Repository access is not DTC authorization.** Repository
    credentials do not automatically authorize every coordination
    operation.
-   **Transport is not protocol.** Git, API, and peer-to-peer links
    carry records; they do not define their semantics.
