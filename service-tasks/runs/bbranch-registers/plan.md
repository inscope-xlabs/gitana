### Gitana Build Branch — Register Implementation Outline

Implementation scaffold · v1.1 · 2 January 2027

Scaffolding scope only

### 1\. Implementation objective

Scaffold the register subsystem of Gitana Build Branch.

The registers serve every Build Branch task. Auto Service Task is one feature of Build Branch and one consumer of the registers, not their owner.

The objective is to establish the persistent data structures, schemas, ownership boundaries, interfaces and basic validation mechanisms, and to give every provisioned task its initial register records.

This is a register implementation outline, not a complete orchestration implementation.

The agent should create the register infrastructure without implementing a task controller, agent dispatch engine, scheduling engine or automated execution lifecycle.

The registers must nevertheless be designed to accommodate those future components without requiring a fundamental data-model redesign.

### 2\. Proposed register inventory

Implement six logically independent registers.

| ID     | Register              | Primary responsibility                                              |
| ------ | --------------------- | ------------------------------------------------------------------- |
| REG-01 | Binding Plan Register | Defines the immutable execution baseline and work-item definitions. |
| REG-02 | Execution Register    | Records task execution instances and their histories.               |
| REG-03 | Claim Register        | Records work-item ownership, leases and fencing generations.        |
| REG-04 | Completion Register   | Tracks work-item lifecycle and completion status.                   |
| REG-05 | Decision Register     | Records operator decisions, approvals and overrides.                |
| REG-06 | Evidence Register     | Records execution, verification, delivery and acceptance evidence.  |

These registers must remain logically separate, even if the initial implementation uses a common storage backend.

### Register relationships

```mermaid

flowchart TD
    A[Binding Plan Register]
    B[Execution Register]
    C[Claim Register]
    D[Completion Register]
    E[Decision Register]
    F[Evidence Register]

    A --> B
    A --> D
    B --> C
    B --> D
    B --> F
    C --> F
    D --> E
    E --> D
    F --> E
```

### 3\. Register specifications

### REG-01 — Binding Plan Register

Purpose: Maintain the authoritative, versioned definition of a task's work programme. For an ordinary task, the frozen contract is the source and the task is the single work item.

Proposed record:

```yaml
binding_plan_id: string
task_id: string
series_id: string   # optional; groups the tasks of one Auto Service Task series
version: integer
status: DRAFT | ACTIVE | SUPERSEDED | CLOSED

source:
  repository: string
  branch: string
  commit_sha: string
  source_digest: string

plan_digest: string
schema_version: string
assignment_policy_version: string

work_items:
  - work_item_id: string
    title: string
    objective: string
    phase_id: string
    dependencies: []
    priority: integer
    eligible_agent_classes: []
    accepted_delivery_methods: []
    preconditions: []
    acceptance_criteria: []
    required_evidence: []
    status: string

phase_gates: []
created_at: timestamp
created_by: string
activated_at: timestamp
```

Requirements:

* Every binding plan must have an immutable version.

* An activated version must not be modified in place.

* Changes create a new version.

* Each execution references the exact binding version and digest.

* Work-item identifiers must remain stable across revisions where their meaning remains unchanged.

* Dependencies must reference valid work-item identifiers.

* Circular dependencies must be rejected.

* Phase gates must be explicitly represented.

* Delivery methods must use the four canonical identifiers: `git_push`, `surface_link_v3`, `unified_diff_v1` and `structured_text_v1`.

* `surface_link_v3` is not implemented yet. The models and schemas must accept the identifier, and validation must reject an activated plan that relies on it.

### REG-02 — Execution Register

Purpose: Record every individual execution of a Build Branch task.

Proposed record:

```yaml
execution_id: string
task_id: string
execution_number: integer

binding_plan_id: string
binding_plan_version: integer
binding_plan_digest: string

status:
  CREATED | READY | RUNNING | PAUSED |
  RECOVERY_REQUIRED | COMPLETED |
  FAILED | CANCELLED

trigger:
  MANUAL | AUTOMATIC | RECOVERY | RETRY

operator_id: string
operator_pin_reference: string

started_at: timestamp
last_activity_at: timestamp
ended_at: timestamp

agent_assignments:
  - agent_id: string
    agent_session_id: string
    work_item_id: string

retry_count: integer
failure_code: string
failure_description: string

created_at: timestamp
updated_at: timestamp
```

Requirements:

* Every execution receives a globally unique ID.

* Execution numbers must be sequential within a task.

* Historical executions must remain retrievable.

* An execution must retain its original binding-plan reference.

* Execution status changes must be auditable.

* A failed execution must not automatically mark its work item as completed.

* Restart recovery must be possible from persisted execution information.

* Operator identity references must not expose authentication secrets.

### REG-03 — Claim Register

Purpose: Maintain authoritative work-item claims and prevent conflicting agent ownership.

Proposed record:

```yaml
claim_id: string
task_id: string
execution_id: string
work_item_id: string

owner:
  agent_id: string
  agent_session_id: string

claim_generation: integer
fencing_token: integer

status:
  ACQUIRED | ACTIVE | RELEASED |
  EXPIRED | REVOKED | SUPERSEDED

acquired_at: timestamp
last_heartbeat_at: timestamp
lease_expires_at: timestamp
released_at: timestamp

release_reason: string
```

Requirements:

* Claims must support atomic acquisition.

* Each acquisition must have a unique claim ID.

* Claim generations must increase monotonically for each work item.

* Fencing tokens must prevent stale claim owners from committing changes.

* Heartbeat and lease expiration must be supported.

* Expired claims must be distinguishable from voluntarily released claims.

* Claim history must be retained.

* Only the current valid claim generation may authorize a protected work-item state transition.

* Concurrent claim attempts must produce one successful owner.

Important: A claim register implemented as an ordinary mutable YAML or JSON file is insufficient for production concurrency. The initial scaffold must define a storage interface that can support atomic transactions.

### REG-04 — Completion Register

Purpose: Maintain the authoritative lifecycle state of every work item.

Proposed record:

```yaml
task_id: string
binding_plan_version: integer

work_items:
  - work_item_id: string

    status:
      NOT_STARTED | ELIGIBLE | CLAIMED |
      EXECUTING | DELIVERY_PENDING |
      IN_REVIEW | REVISION_REQUIRED |
      ACCEPTED | DONE | BLOCKED |
      FAILED | CANCELLED

    current_execution_id: string
    current_claim_id: string
    claim_generation: integer

    attempts: integer
    delivery_ids: []

    completed_at: timestamp
    accepted_at: timestamp
    last_updated_at: timestamp

    blocking_reason: string
    revision_reason: string
    completion_evidence_ids: []
```

Requirements:

* Every binding-plan work item must have a corresponding completion entry.

* State transitions must follow an explicit transition policy.

* Invalid transitions must be rejected.

* `DONE` must require an accepted completion outcome.

* `IN_REVIEW` must not be treated as completed.

* Reopened work must retain its previous completion history.

* Dependency invalidation must be supported.

* Completion records must reference their supporting evidence.

### REG-05 — Decision Register

Purpose: Preserve authoritative operator decisions affecting task execution.

Proposed record:

```yaml
decision_id: string
task_id: string
execution_id: string

decision_type:
  APPROVE | REJECT | OVERRIDE |
  WAIVE_DEPENDENCY | AUTHORIZE_PHASE |
  RESUME | CANCEL | REOPEN

target:
  work_item_id: string
  phase_id: string

operator_id: string
operator_pin_reference: string

decision: string
reason: string

scope: string
conditions: []

evidence_ids: []

created_at: timestamp
effective_at: timestamp
expires_at: timestamp

supersedes_decision_id: string
```

Requirements:

* Decisions must be attributable to an authorised operator.

* Decisions must be append-only.

* Previous decisions must never be silently overwritten.

* Overrides must identify their scope and justification.

* Dependency waivers must identify the affected dependency.

* Phase approvals must reference the relevant phase gate.

* Expiring decisions must be enforceable.

* Reversal must create a new decision referencing the original.

* Agents must not be permitted to manufacture operator approvals.

### REG-06 — Evidence Register

Purpose: Provide a unified index of verifiable evidence supporting execution and completion decisions.

Proposed record:

```yaml
evidence_id: string
task_id: string
execution_id: string
work_item_id: string

evidence_type:
  EXECUTION_LOG | VERIFICATION |
  DELIVERY_ARTIFACT | REVIEW_RESULT |
  ACCEPTANCE | FAILURE |
  RECOVERY | OPERATOR_APPROVAL

source:
  agent_id: string
  agent_session_id: string
  component: string

artifact:
  uri: string
  media_type: string
  digest_algorithm: string
  digest: string
  size_bytes: integer

delivery:
  delivery_id: string
  delivery_method: string

verification:
  verifier_id: string
  result: string
  verified_at: timestamp

created_at: timestamp
metadata: {}
```

Requirements:

* Evidence records must have unique IDs.

* Evidence should be immutable once committed.

* Artifact references must be verifiable.

* Digests must be validated where applicable.

* Evidence must be traceable to its execution and work item.

* Missing or inaccessible evidence must be detectable.

* Evidence records must not contain credentials or authentication tokens.

* Evidence retention and artifact retention must be treated separately.

### 4\. Register ownership and mutation permissions

The registers must not all be writable by every component.

| Register     | Authoritative writer | Other permitted access           |
| ------------ | -------------------- | -------------------------------- |
| Binding Plan | Binding Plan Manager | Read-only consumers              |
| Execution    | Execution Manager    | Controller and recovery services |
| Claim        | Claim Manager        | Execution Coordinator            |
| Completion   | Completion Manager   | Assignment and review services   |
| Decision     | Decision Manager     | Authorised operator interface    |
| Evidence     | Evidence Manager     | Read-only consumers              |

Additional rules:

* All mutations must pass through their respective register interfaces.

* Direct file modification must not be an operational mutation mechanism.

* Register changes must be validated before persistence.

* Cross-register updates must support transaction boundaries or recoverable reconciliation.

* Every mutation must carry an actor and correlation context.

* Register readers must be able to detect stale or inconsistent records.

* The system must distinguish authoritative records from derived views and cached copies.

### 5\. Shared register infrastructure

Implement a common infrastructure layer rather than six unrelated storage implementations.

Required interfaces:

```kotlin
interface Register<T> {
    suspend fun get(id: String): T?
    suspend fun create(record: T): T
    suspend fun validate(record: T): ValidationResult
}

interface VersionedRegister<T> : Register<T> {
    suspend fun getVersion(
        id: String,
        version: Long
    ): T?
}

interface AppendOnlyRegister<T> : Register<T> {
    suspend fun append(record: T): T
    suspend fun history(id: String): List<T>
}

interface TransactionalRegister {
    suspend fun <T> transaction(
        block: suspend RegisterTransaction.() -> T
    ): T
}

interface RegisterTransaction
```

These are scaffolding contracts, not a requirement to implement the complete orchestration engine now.

The implementation must also provide:

* Common serialization and deserialization.

* Schema version identification.

* Schema migration interfaces.

* Record validation.

* Timestamp normalization.

* Unique identifier generation.

* Digest utilities.

* Persistence abstraction.

* Error classification.

* Audit metadata.

* Concurrency-control abstraction.

* Register health and integrity checks.

### 6\. Proposed source structure

Keep all Android application implementation under the existing `bbranch` module and its established source layout.

Proposed structure:

```text
bbranch/
└── src/
    ├── main/
    │   ├── kotlin/
    │   │   └── com/inscopexlabs/gitana/bbranch/
    │   │       └── registers/
    │   │           ├── api/
    │   │           │   ├── Register.kt
    │   │           │   ├── VersionedRegister.kt
    │   │           │   └── RegisterTransaction.kt
    │   │           │
    │   │           ├── model/
    │   │           │   ├── BindingPlanRecord.kt
    │   │           │   ├── ExecutionRecord.kt
    │   │           │   ├── ClaimRecord.kt
    │   │           │   ├── CompletionRecord.kt
    │   │           │   ├── DecisionRecord.kt
    │   │           │   └── EvidenceRecord.kt
    │   │           │
    │   │           ├── schema/
    │   │           │   ├── RegisterSchema.kt
    │   │           │   └── SchemaVersion.kt
    │   │           │
    │   │           ├── validation/
    │   │           │   ├── RegisterValidator.kt
    │   │           │   ├── StateTransitionValidator.kt
    │   │           │   └── DependencyValidator.kt
    │   │           │
    │   │           ├── storage/
    │   │           │   ├── RegisterStorage.kt
    │   │           │   └── RegisterIntegrityChecker.kt
    │   │           │
    │   │           └── implementation/
    │   │               ├── BindingPlanRegister.kt
    │   │               ├── ExecutionRegister.kt
    │   │               ├── ClaimRegister.kt
    │   │               ├── CompletionRegister.kt
    │   │               ├── DecisionRegister.kt
    │   │               └── EvidenceRegister.kt
    │   │
    │   └── resources/
    │       └── registers/
    │           └── schemas/
    │
    └── test/
        └── kotlin/
            └── com/inscopexlabs/gitana/bbranch/
                └── registers/
```

The agent must inspect the existing module before creating directories, avoid duplicating existing abstractions and follow the repository's actual package and coding conventions.

### Register files for every task

Registers are individual, machine-readable files: one JSON file per record, under `.bbranch/tasks/<task_id>/registers/<register>/<record_id>.json`.

* Only the app writes them, through the register interfaces. Agents never write under `.bbranch/`, and that rule does not change.

* Provisioning any task writes its first binding plan record and its completion record, in state `NOT_STARTED`.

* A contract revision writes a new binding plan version and leaves earlier ones unchanged.

* The other four registers receive records when their events are implemented. This scaffold does not produce them.

* Tasks provisioned before this change have no register files and must keep working.

* Keep the provisioning logic in a new file; existing large files must not grow.

### 7\. Initial scaffold deliverables

The implementing agent should produce:

| ID  | Deliverable                  | Expected result                       |
| --- | ---------------------------- | ------------------------------------- |
| D1  | Six register data models     | Compilable Kotlin models              |
| D2  | Register interfaces          | Common persistence contracts          |
| D3  | Schema definitions           | Versioned serialization schemas       |
| D4  | Validation framework         | Structural and semantic validation    |
| D5  | State transition definitions | Explicit permitted transitions        |
| D6  | Storage abstraction          | Replaceable persistence backend       |
| D7  | Transaction abstraction      | Atomicity-capable contract            |
| D8  | Integrity checker            | Cross-register consistency checks     |
| D9  | Unit tests                   | Model, schema and validation coverage |
| D10 | Register documentation       | Ownership, schemas and usage          |
| D11 | Register files at provisioning | Initial records for every task        |

### 8\. Explicit implementation exclusions

To keep the scaffold focused, do not implement:

* Task controller, including the Service Task Controller.

* Automatic agent invocation.

* Assignment and priority engine.

* Agent capability discovery.

* Agent scheduling.

* Actual lease acquisition and renewal orchestration.

* Delivery execution.

* Automatic review and merge.

* User interface.

* Background service orchestration.

The interfaces must accommodate these future capabilities without pretending they are already operational.

### 9\. Scaffold acceptance criteria

* All six registers have independent models.

* All six registers have defined ownership.

* Register schemas are versioned.

* Serialization and deserialization work.

* Invalid records are rejected.

* Completion state transitions are validated.

* Binding-plan versions are immutable.

* Decision and evidence histories are append-only.

* Claim storage exposes atomicity and fencing contracts.

* Cross-register integrity checks are implemented.

* Persistence is abstracted from register business logic.

* Unit tests cover normal and failure cases.

* Provisioning any task writes its initial register files, and they pass validation.

* Existing Build Branch functionality remains unaffected.

* No orchestration functionality is falsely represented as implemented.

Implementation boundary: Deliver a compilable, tested register subsystem with clearly defined extension points. Do not expand this task into implementation of orchestration or of the Auto Service Task feature.

My architectural preference: Treat these six registers as the foundational data layer of Build Branch. They should become reusable infrastructure rather than tightly coupled files that only one feature understands.

This will make subsequent implementation of orchestration, distributed execution, recovery and multi-agent coordination considerably easier.
