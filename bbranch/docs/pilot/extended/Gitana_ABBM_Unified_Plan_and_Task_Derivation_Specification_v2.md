# Abstract Build Branch Model (ABBM)

## Unified Plan and Task Derivation Specification v2

**Status:** Proposed specification for review\
**Version:** 2.0\
**Supersedes:** Abstract Model Branch Plan --- End-to-End Specification
(v1)\
**Primary purpose:** Define a reusable, agent-agnostic architecture for
deriving compliant Build Branch Tasks (BBTs) from external context and
existing plans.

------------------------------------------------------------------------

## 1. Scope and intent

### 1.1 Purpose

Given zero or more external context artifacts, derive one or more
compliant Build Branch Tasks (BBTs). Inputs may include arbitrary
context or an existing plan containing programmes, phases, stages, work
packages, deliverables, or other task-bearing structures.

ABBM v2 unifies two derivation paths:

1.  **General Context Derivation (GCD):** derive BBTs from supplied
    requirements and supporting context that do not necessarily form an
    existing plan.
2.  **Plan-to-Task Derivation (PTD):** derive BBTs from an existing
    plan, including selected individual stages, groups of stages,
    phases, or other explicitly supported plan units.

Both paths use the same abstract model, materialized plan, validation,
authorization, generation, provenance, and update contracts. PTD is a
specialized plan-aware derivation capability, not a separate
task-generation system.

### 1.2 Lifecycle

The unified lifecycle is:

**Ingest → Classify → Map → Derive → Assess → Validate → Track →
Authorize → Generate → Update**

The lifecycle retains the original v1 separation between system
processing and user-controlled gates:

-   The user validates the materialized Hybrid Build Plan (HBP).
-   The user explicitly authorizes BBT generation.
-   No BBT is created before valid authorization.
-   Generation creates tasks in a non-executing state. Dispatch and
    execution remain separate operations.

### 1.3 Design objectives

ABBM v2 MUST:

-   Be independent of any particular planning methodology, document
    format, AI provider, agent, or execution platform.
-   Support both unstructured context derivation and structured or
    semi-structured plan derivation.
-   Produce standalone, independently understandable BBT packages.
-   Preserve source identity, source versions, explicit bindings, and
    derivation provenance.
-   Make dependencies explicit; never silently infer or invent required
    dependencies.
-   Preserve user control over validation and authorization.
-   Detect relevant source changes and invalidate affected derived
    objects.
-   Avoid silently mutating previously generated tasks.
-   Support selective and batch generation with deterministic,
    idempotent behavior.
-   Keep source access read-only and use task-scoped grants for
    execution context.

### 1.4 Non-goals

This specification does not define:

-   BBT execution semantics beyond creation in a non-executing state.
-   The internal implementation of the Build Branch workflow or
    orchestration engine.
-   Agent selection, agent capability grading, or execution-role policy.
-   Write access to source repositories or source artifacts.
-   A particular user-interface implementation.
-   A mandatory plan-authoring methodology or document syntax.

------------------------------------------------------------------------

## 2. Terminology

### 2.1 Source Artifact (SA)

Any supplied or referenced external context, including a repository,
document, URL, prior conversation, file, structured data file, or other
retrievable source.

### 2.2 Primary Plan Artifact (PPA)

The source artifact designated as the authoritative source of a plan's
hierarchy, work units, objectives, and plan-level relationships. A
derivation MAY identify more than one primary plan artifact only where
the user explicitly establishes a combined or coordinated plan.

### 2.3 Supporting Context Artifact (SCA)

An artifact that informs interpretation or execution but does not itself
define the authoritative plan hierarchy. Examples include architecture
documents, coding standards, technical specifications, repository
documentation, prior decisions, and reference files.

### 2.4 Abstract Build Branch Model (ABBM)

The versioned, declarative, data-free schema defining required input
slots, rules, decomposition policies, task-package requirements, and
acceptance criteria. An ABBM contains no instance-specific source data.

### 2.5 Hybrid Build Plan (HBP)

A materialized instance of an ABBM, with source-artifact data, plan
structure, explicit bindings, user inputs, and permitted defaults bound
into the model's slots.

### 2.6 Plan Structure

The recognized hierarchy and relationships of a PPA, including
programme, phase, stage, work package, deliverable, and other plan-unit
types. Not every plan uses every level.

### 2.7 Plan Unit

A uniquely identifiable node in the recognized plan structure. A plan
unit may be a programme, phase, stage, work package, deliverable, or
another declared unit type.

### 2.8 Stage

A plan unit representing a bounded body of work within a larger plan. A
stage is a common PTD selection and derivation unit, but the model MAY
support other plan-unit types.

### 2.9 Binding

An explicit, auditable edge from an ABBM input slot or plan-model field
to an SA, a selected portion of an SA, or a literal user-provided value.

### 2.10 Input-State Hash (ISH)

A deterministic content hash over all inputs that affect a particular
HBP derivation state, including bound SA versions, selected source
locations, user inputs, model version, applicable defaults, and
derivation-policy versions.

### 2.11 Dependency

A declared relationship where a change to one source, binding, plan
unit, prerequisite, or policy can affect a derived HBP or BBT.
Dependencies MUST be represented explicitly in the applicable dependency
graph.

### 2.12 Execution Prerequisite

A declared condition, output, decision, or artifact that must be
available before a BBT can be executed. An execution prerequisite is
distinct from a source binding: the former governs execution readiness;
the latter establishes derivation inputs.

### 2.13 Context Inheritance

The controlled propagation of relevant programme-level, phase-level, or
parent-unit information into a selected child plan unit and its
resulting BBT package.

### 2.14 Derivation Readiness

An assessment of whether a selected plan unit contains sufficient,
consistent, and sufficiently bounded information to proceed to task
derivation or generation.

### 2.15 Stale

A derived object whose recorded parent state, model, binding, policy, or
other declared dependency no longer matches its current state.

### 2.16 Provenance

The immutable, auditable record connecting a BBT to its ABBM version,
HBP, source artifacts and versions, bindings, selected plan unit,
authorization, and generation state.

------------------------------------------------------------------------

## 3. Actors and responsibilities

### 3.1 User / Operator

The user:

-   Supplies or selects source artifacts.
-   Identifies or confirms the primary plan artifact.
-   Resolves ambiguous plan structures and material omissions.
-   Reviews the derived HBP.
-   Validates a specific HBP state.
-   Selects the plan units and generation cardinality.
-   Explicitly authorizes BBT generation.
-   Reviews stale-state notifications and approves any required
    re-derivation or regeneration.

### 3.2 Planner

The Planner:

-   Ingests and classifies source artifacts.
-   Recognizes plan structure where PTD is used.
-   Maps source data and user inputs to ABBM slots.
-   Maintains explicit bindings and dependency graphs.
-   Derives HBP content and task candidates.
-   Performs derivation-readiness assessment.
-   Emits change and invalidation signals.

The Planner MUST distinguish source-supported facts from unresolved or
inferred interpretations. It MUST NOT silently fill required slots with
invented values.

### 3.3 Validator

The Validator:

-   Checks ABBM-required slots and rules.
-   Checks plan-structure consistency where applicable.
-   Checks task-package completeness and standalone sufficiency.
-   Checks dependency declarations and context inheritance.
-   Checks that validation applies to the current ISH.
-   Produces actionable, slot-level and plan-unit-level deficiencies.

### 3.4 RORG

RORG provides read-only source-context access and, where supported,
dependency-change signals. RORG remains a context-access boundary and is
not the owner of ABBM derivation policy.

### 3.5 Generator

The Generator:

-   Creates BBTs only after valid authorization.
-   Applies the authorized decomposition and selection policy.
-   Produces deterministic, idempotent task packages.
-   Records generation outcomes and provenance.
-   Does not dispatch or execute generated tasks.

### 3.6 Executor

The Executor consumes authorized, created BBTs through the separate
Build Branch execution system. Execution is outside this specification
except for the task-scoped context-access requirements in §15.

------------------------------------------------------------------------

## 4. Architectural model

### 4.1 Unified derivation architecture

ABBM v2 defines a common derivation architecture with two supported
entry paths:

**General Context Derivation**

`Source Artifacts + User Inputs → ABBM Mapping → HBP → BBT Candidates`

**Plan-to-Task Derivation**

`Primary Plan Artifact + Supporting Context → Plan Recognition → Plan-Unit Selection → ABBM Mapping → HBP → BBT Candidates`

Both paths converge on the same HBP validation, user authorization, BBT
generation, provenance, and update mechanisms.

### 4.2 Abstract model and materialized plan separation

The ABBM MUST remain declarative and data-free. Instance-specific
information belongs in the HBP and its bindings.

An HBP MUST identify:

-   The ABBM identifier and exact version.
-   The derivation mode (GCD or PTD).
-   The source artifacts and their versions.
-   The primary plan artifact, when PTD is used.
-   The recognized plan structure and selected plan units, when PTD is
    used.
-   All explicit bindings and their selectors.
-   User-provided inputs and applicable defaults.
-   Context inheritance decisions.
-   Scope and decomposition policy.
-   Dependency graph and current state.
-   Current ISH and validation record.

### 4.3 Primary and supporting source roles

The HBP MUST distinguish PPAs from SCAs.

-   The PPA defines the authoritative plan hierarchy and plan-unit
    content.
-   SCAs provide supporting context, constraints, standards, or
    references.
-   A supporting artifact MUST NOT silently override the PPA's hierarchy
    or scope.
-   Conflicting source statements MUST be surfaced for resolution or
    explicitly represented as unresolved conflicts.
-   The user MAY explicitly designate a source as authoritative for a
    particular subject or field.

### 4.4 Conceptual data flow

`PPA / SCAs / User Inputs → Source Registry → Classification → Plan Recognition (PTD) → ABBM Mapping → HBP → Readiness Assessment → Validation → Authorization → BBT Generation`

Plan recognition is optional for GCD and required for PTD.

------------------------------------------------------------------------

## 5. Data model

The following structures define the logical contract. Implementations
MAY use different physical representations provided the required
semantics are preserved.

### 5.1 SourceArtifact

`SourceArtifact: {id, role, type, uri, version_hash, retrieved_at, access_ref}`

Where:

-   `role` is `PRIMARY_PLAN`, `SUPPORTING_CONTEXT`, or
    `GENERAL_CONTEXT`.
-   `type` identifies the artifact format or source class.
-   `version_hash` identifies the retrieved content version.
-   `access_ref` identifies the permitted access mechanism; it MUST NOT
    expose raw credentials.

### 5.2 AbstractModel

`AbstractModel: {id, version, derivation_modes[], slots[], rules[], decomposition_policies[], task_package_contract, acceptance_criteria[]}`

The model contains declarative requirements and policies, not instance
data.

### 5.3 PlanUnit

`PlanUnit: {id, stable_key, type, parent_id, source_artifact_id, source_locator, title, objective, description, scope, deliverables[], acceptance_criteria[], dependencies[], context_refs[], status}`

Requirements:

-   `stable_key` MUST be stable within the identity and versioning rules
    of the source plan.
-   `source_locator` MUST identify the source location or selector from
    which the unit was recognized.
-   Missing fields MUST remain explicitly missing or unresolved.
-   `parent_id` MUST identify the parent unit where a hierarchy exists.
-   `dependencies[]` MUST contain declared relationships, not guessed
    relationships.

### 5.4 PlanStructure

`PlanStructure: {primary_plan_artifact_id, plan_id, plan_version, units[], hierarchy_edges[], dependency_edges[], unresolved_items[], recognition_method, recognition_version}`

The structure MUST preserve both hierarchy and dependency relationships
as distinct edge types.

### 5.5 Binding

`Binding: {slot_id, source_artifact_id | literal, selector, binding_hash, source_role, plan_unit_id}`

A binding MUST identify the source and selector precisely enough to
reproduce the bound value. A literal MUST identify its origin as
user-provided or an explicitly permitted model default.

### 5.6 HybridPlan

`HybridPlan: {id, abstract_model_id, abstract_model_version, derivation_mode, source_artifacts[], primary_plan_artifact_id, plan_structure, selected_plan_unit_ids[], bindings[], summary, context_urls[], scope, decomposition_policy, dependency_graph, readiness, state, ish, validated_at, validated_by}`

### 5.7 Summary

`Summary: {programme, phases[], stages[], plan_units[], descriptions[], objectives[], scope, deliverables[], context_urls[]}`

The summary is a navigable representation of the materialized plan. It
MUST NOT replace the underlying plan-unit records or bindings.

### 5.8 TaskCandidate

`TaskCandidate: {candidate_id, source_plan_unit_id, task_scope, inherited_context_refs[], prerequisite_refs[], proposed_spec, readiness, deficiencies[], decomposition_key}`

Task candidates are reviewable derivation outputs. They are not BBTs and
MUST NOT be represented as created or executable tasks.

### 5.9 BuildBranchTask

`BuildBranchTask: {id, hybrid_plan_id, source_plan_unit_id, ish_at_generation, model_version, decomposition_key, spec, state, execution_ref, provenance_ref}`

### 5.10 Provenance

Every HBP MUST reference its ABBM version, source artifacts, bindings,
plan structure where applicable, and ISH. Every BBT MUST reference its
HBP, selected plan unit or derivation scope, generation ISH,
authorization record, and exact source versions.

------------------------------------------------------------------------

## 6. Lifecycle stages

### 6.1 Ingest

Accept zero or more SAs. Compute or obtain a content `version_hash`,
register the artifact, record retrieval metadata, and preserve the
access reference.

A source that cannot be read or versioned sufficiently for the requested
derivation MUST be reported as unavailable or partially available. The
Planner MUST NOT claim to have inspected inaccessible content.

### 6.2 Classify

Classify each artifact as PPA, SCA, or general context. The user MUST be
able to confirm or correct the classification.

Where the primary plan is ambiguous, the Planner MUST request
clarification rather than silently selecting an authority.

### 6.3 Map

Map source data, direct user input, and explicitly permitted defaults
onto ABBM slots.

Unbound required slots MUST remain explicit null/unresolved values. No
required information may be silently inferred.

For PTD, mapping includes the recognized plan hierarchy, plan-unit
content, selected units, and relevant source locators.

### 6.4 Recognize plan structure (PTD)

Identify plan units, hierarchy, source locations, and explicitly stated
relationships in the PPA.

Recognition MUST:

-   Preserve source terminology where practical.
-   Identify programme, phase, stage, work-package, deliverable, or
    other declared unit types.
-   Preserve parent-child hierarchy separately from dependency
    relationships.
-   Record ambiguous boundaries, missing identifiers, duplicate
    identifiers, and conflicting statements.
-   Maintain traceability from every recognized plan unit to its source
    location.
-   Distinguish explicitly stated dependencies from possible but
    unconfirmed relationships.

Recognition MAY use deterministic parsing, AI-assisted interpretation,
or a combination. Regardless of method, uncertain results MUST be marked
and made reviewable.

### 6.5 Select plan units (PTD)

The user MAY select one or more plan units for derivation, including:

-   One individual stage.
-   Multiple selected stages.
-   An entire phase.
-   A programme or other supported plan scope.
-   A selected group of deliverables or work packages, where the ABBM
    permits it.

Selection MUST be explicit and recorded in the HBP. Selecting a parent
unit MUST NOT silently imply that every descendant is independently
suitable as a task; the applicable decomposition policy governs that
decision.

### 6.6 Derive

Materialize the HBP summary, selected plan-unit records, bindings,
inherited context, dependency graph, scope, and task candidates.

For GCD, derive task candidates from the supplied context and declared
scope.

For PTD, derive candidates from the selected plan units using the
declared decomposition policy.

### 6.7 Assess readiness

Evaluate each selected plan unit and candidate against the readiness
classifications in §11.

Readiness assessment MUST identify missing information, scope problems,
unresolved conflicts, dependency gaps, and decomposition concerns. It
MUST NOT silently repair source deficiencies.

### 6.8 Validate

The system performs formal compliance checks. The user reviews and
validates the HBP at a specific ISH, as defined in §12.

### 6.9 Track

Maintain the binding and dependency graphs. Detect declared dependency
changes and invalidate affected objects under §14.

### 6.10 Authorize

The user explicitly authorizes generation against a specific validated
HBP ISH, selected plan units, decomposition policy, and target
cardinality.

### 6.11 Generate

Generate the authorized BBTs in state `CREATED`, not `DISPATCHED`.
Generation is deterministic and idempotent under §13.

### 6.12 Update

Apply the stale-state and re-derivation rules in §14. Previously
generated tasks are retained and never silently overwritten.

------------------------------------------------------------------------

## 7. Plan structure and hierarchy requirements

### 7.1 Flexible hierarchy

ABBM MUST NOT require every plan to use a fixed hierarchy such as
programme → phase → stage. Plans may have different levels and names.

The recognized structure MUST represent each plan unit's type, parent
relationship, source locator, and stable identity where available.

### 7.2 Stable plan-unit identity

A plan unit SHOULD use an explicit source identifier where one exists.
Otherwise, the Planner MAY create a derived stable key using a
documented deterministic method based on source identity and structural
location.

A derived key MUST NOT be presented as an identifier authored by the
source.

If source edits make identity matching uncertain, the unit MUST be
treated as changed or unresolved rather than incorrectly matched.

### 7.3 Source locators

A source locator SHOULD include the most precise reproducible location
available, such as:

-   Repository path and commit.
-   Document identifier and heading path.
-   Page and section.
-   Structured-data path or object key.
-   URL and stable fragment, where available.

### 7.4 Structural ambiguity

If the system cannot reliably determine where a stage begins or ends, it
MUST report the ambiguity. It MAY offer candidate interpretations, but
the selected interpretation must be confirmed or explicitly authorized
by the user before validation.

### 7.5 Hierarchy is not dependency

Parent-child containment MUST NOT automatically be interpreted as an
execution dependency. A stage may inherit context from its parent
without requiring the parent to be executed as a task.

Likewise, sibling ordering or numbering MUST NOT automatically establish
a dependency unless the plan states it or the user confirms it.

------------------------------------------------------------------------

## 8. Dependency and context inheritance

### 8.1 Two distinct dependency domains

ABBM v2 distinguishes:

1.  **Derivation dependencies:** source artifacts, bindings, model
    policies, and plan-unit information that affect the HBP or
    candidate.
2.  **Execution prerequisites:** predecessor tasks, decisions, outputs,
    or artifacts that must be available for a BBT to execute correctly.

These domains MUST be separately represented, even where a single source
artifact participates in both.

### 8.2 Explicit dependency graph

All dependencies MUST be declared in a graph with typed edges and
provenance.

A dependency edge SHOULD identify:

`{from_id, to_id, dependency_type, source_basis, required_condition, change_effect}`

The system MUST NOT silently infer dependencies from sequence numbers,
proximity, hierarchy, naming, or presumed workflow conventions.

### 8.3 Dependency types

Implementations SHOULD support at least:

-   `DERIVATION_SOURCE`: source content affects the derived plan or
    task.
-   `EXECUTION_PREREQUISITE`: an output or condition is required before
    execution.
-   `CONTEXT_REFERENCE`: information must be available to understand or
    execute the task.
-   `DECISION_PREREQUISITE`: a decision or approval must exist.
-   `ORDERING_CONSTRAINT`: a declared ordering condition applies without
    necessarily requiring a predecessor task output.

### 8.4 Stage dependencies

Where a plan explicitly states that Stage B depends on Stage A, PTD MUST
preserve that relationship as an execution prerequisite or other
appropriate typed edge.

If a stage depends on a specific output from an earlier stage, the
prerequisite SHOULD identify that output or its expected artifact
reference.

### 8.5 Dependency resolution

A prerequisite is resolved only when the required condition or artifact
is verifiably available. A task MUST NOT be marked dependency-ready
merely because its predecessor task has been created.

A generated BBT MAY be created while an execution prerequisite remains
outstanding, provided the unresolved prerequisite is clearly represented
and the task is not incorrectly presented as ready for execution.

### 8.6 Context inheritance

Context may originate at programme, phase, stage, or supporting-artifact
level.

The Planner MUST apply explicit inheritance rules:

-   Inherit only context relevant to the selected unit and its task
    scope.
-   Preserve the source and scope of each inherited item.
-   Preserve applicable programme-wide constraints.
-   Apply child-level overrides only where the source or user explicitly
    establishes an override.
-   Surface contradictory inherited and local instructions.
-   Do not silently discard conflicting requirements.
-   Avoid copying unrelated parent content into every task.

### 8.7 Standalone task context

Each BBT MUST contain, or provide stable task-scoped references to, all
context necessary for the executing agent to understand the task without
reconstructing the original plan.

Where context is referenced rather than embedded, the task package MUST
identify the exact source/version and provide a supported access route.
Required context MUST NOT depend on an unversioned, mutable reference
alone.

### 8.8 Missing or unresolved prerequisites

Missing prerequisites MUST be recorded explicitly. They MUST NOT be
converted into invented outputs, assumptions, or completion claims.

------------------------------------------------------------------------

## 9. Task derivation and decomposition

### 9.1 Declared decomposition policy

Decomposition MUST be governed by a versioned ABBM policy and recorded
in the HBP. The Generator MUST apply the authorized policy verbatim.

Supported policies SHOULD include:

-   One BBT per selected plan unit.
-   One BBT per phase.
-   One BBT per deliverable.
-   One BBT per declared scope unit.
-   Multiple BBTs from a selected unit using a declared decomposition
    rule.

### 9.2 One task per selected stage

PTD MUST support a `ONE_PER_SELECTED_STAGE` policy.

Under this policy, each selected stage produces one task candidate,
subject to readiness and validation. If a stage is too broad to be
safely represented as one independently executable task, the system MUST
flag it for decomposition or clarification rather than silently
producing an oversized task.

### 9.3 Stage decomposition

A stage MAY be decomposed into multiple task candidates only when:

-   The stage contains independently bounded work units or deliverables;
    and
-   The decomposition policy permits it; and
-   Each resulting candidate has a clear scope, outputs, and acceptance
    criteria; and
-   Cross-task dependencies and shared context are represented
    explicitly.

The system MUST NOT split a stage merely to achieve an arbitrary task
count.

### 9.4 Decomposition stability

Each generated candidate MUST have a deterministic `decomposition_key`.
The key MUST distinguish separate tasks derived from the same HBP and
source plan unit.

### 9.5 Task scope boundaries

Each candidate MUST identify:

-   What is included.
-   What is excluded, where exclusions are material.
-   The target repository or work area, if applicable.
-   Constraints and applicable standards.
-   Expected deliverables.
-   Acceptance criteria.
-   Required validation and evidence.
-   Declared prerequisites and context references.

### 9.6 No scope expansion by convenience

The Planner MUST NOT add implementation work merely because it appears
useful or customary. Any proposed scope addition not supported by the
source plan or explicit user input MUST be identified as a
recommendation requiring approval, not silently included in the task.

------------------------------------------------------------------------

## 10. Standalone BBT package contract

### 10.1 General requirement

A BBT MUST be independently understandable and executable within its
declared scope, subject to its explicitly stated prerequisites and
task-scoped context grants.

An executing agent MUST NOT need to infer missing instructions from the
original plan or from an unavailable prior conversation.

### 10.2 Required task-package content

The task package MUST include, where applicable:

1.  Unique task identity and concise title.
2.  Objective and intended outcome.
3.  Scope and boundaries.
4.  Source-plan identity and originating plan-unit identity for PTD.
5.  Relevant inherited programme and phase context.
6.  Implementation or work instructions.
7.  Target repository, branch, path, or work area where applicable.
8.  Constraints, standards, and authoritative decisions.
9.  Explicit dependencies and prerequisite conditions.
10. Required inputs and source references.
11. Deliverables and expected output locations.
12. Verifiable acceptance criteria.
13. Required tests, checks, or validation evidence.
14. Reporting and completion requirements.
15. Known uncertainties, assumptions, and unresolved items.
16. Provenance and source-version references.

### 10.3 Completeness rule

A task candidate MUST NOT pass validation if a required element is
absent, ambiguous, contradictory, or dependent on silent inference.

A task may contain explicitly identified unresolved execution
prerequisites only where the ABBM policy permits task creation in a
blocked or conditional state. This exception does not waive required
task-package completeness.

### 10.4 Context packaging

The Generator MUST preserve the distinction between:

-   Content embedded directly in the task.
-   Versioned references retrieved through an approved access mechanism.
-   Execution prerequisites that must be satisfied separately.

The task package MUST NOT include raw credentials, access tokens, or
secrets.

### 10.5 Agent and platform neutrality

The BBT contract MUST describe the work and required evidence without
requiring a particular AI provider, agent identity, model, user
interface, or execution platform.

Platform-specific execution hints MAY be included as optional metadata,
but MUST NOT replace the portable task instructions.

------------------------------------------------------------------------

## 11. Derivation readiness assessment

### 11.1 Purpose

Readiness assessment determines whether a selected plan unit can be
safely converted into a compliant task candidate. It is distinct from
formal HBP validation and user authorization.

### 11.2 Readiness classifications

Each selected plan unit and candidate MUST receive one of these
classifications:

-   **READY:** sufficient information and bounded scope exist to
    proceed.
-   **CONDITIONAL:** derivation can proceed only after identified
    corrections or explicit treatment of non-critical deficiencies.
-   **BLOCKED:** critical information, authority, or prerequisites
    required for valid derivation are missing or unresolved.
-   **DECOMPOSITION_REQUIRED:** the selected unit is too broad or
    internally divisible to produce a sound single task under the
    selected policy.

### 11.3 Assessment dimensions

The assessment SHOULD evaluate:

-   Objective clarity.
-   Scope boundaries.
-   Required input availability.
-   Deliverable specificity.
-   Acceptance-criteria quality.
-   Context sufficiency.
-   Dependency completeness.
-   Source authority and conflict status.
-   Task independence.
-   Decomposition suitability.
-   Validation and reporting requirements.

### 11.4 Assessment evidence

Every classification MUST include its reasons and supporting source
references. The system MUST distinguish source-backed findings from
model-generated suggestions.

### 11.5 Readiness does not equal compliance

A READY classification does not itself establish HBP compliance or
authorize BBT generation. Formal validation and user authorization
remain mandatory.

### 11.6 Deficiency handling

The Planner MAY propose corrections, clarifying questions, or
decomposition options. Required information MUST be supplied or
explicitly resolved by an authorized user. The system MUST NOT silently
invent missing source requirements.

------------------------------------------------------------------------

## 12. Validation rules and user validation gate

### 12.1 System compliance

An HBP is compliant only if:

a.  All ABBM-required slots are bound.\
b.  All applicable ABBM rules evaluate true against bound values.\
c.  Required context URLs resolve read-only through RORG or another
    explicitly approved access mechanism.\
d.  Scope is non-empty and within ABBM constraints.\
e.  For PTD, the primary plan artifact and selected plan units are
    identified and traceable.\
f.  Plan hierarchy and dependency relationships are structurally valid
    or all material uncertainties are explicitly resolved.\
g.  Required context inheritance is complete and conflicts are resolved
    or handled under an explicit policy.\
h.  Every proposed BBT satisfies the standalone task-package contract.\
i.  The decomposition policy and task cardinality are explicit and
    reproducible.\
j.  No required field relies on silent inference.

### 12.2 Validation result

Validation MUST produce:

-   Overall compliance state.
-   HBP ISH against which validation was performed.
-   ABBM identifier and version.
-   Selected plan units and decomposition policy, where applicable.
-   Slot-level errors.
-   Plan-unit-level errors.
-   Dependency and context errors.
-   Task-candidate deficiencies.
-   Source references supporting each material finding.

### 12.3 User validation gate

The HBP cannot proceed to authorization unless its state is `VALIDATED`
and its validated ISH equals the current ISH.

Validation attaches to a specific ISH, not to a moving HBP.

### 12.4 Rejection

User rejection returns the HBP to `DRAFT` with user annotations and
recorded reasons. Rejection does not delete the prior validation event.

### 12.5 Revalidation

Revalidation is mandatory after any material dependency or policy change
that changes the HBP ISH.

------------------------------------------------------------------------

## 13. Authorization, generation, and cardinality

### 13.1 Authorization gate

No BBT may exist before an explicit user authorization action.

Authorization MUST identify:

`{user, hbp_id, ish, selected_plan_unit_ids, decomposition_policy, cardinality, timestamp}`

### 13.2 Authorization validity

Authorization is valid only for the exact HBP ISH, selected units,
decomposition policy, and cardinality against which it was granted.
Authorization against a stale ISH MUST be rejected.

### 13.3 Selection and cardinality

The user MUST be able to authorize:

-   A single selected plan unit.
-   A selected subset of plan units.
-   All eligible units within a selected phase or other parent scope.
-   All eligible units within the HBP.
-   A permitted decomposition of selected units into multiple BBTs.

The system MUST report the expected candidate and BBT count before
authorization. The user MUST be able to review individual candidates and
exclude or defer candidates where the policy allows selective
generation.

### 13.4 Generation

Generation emits authorized BBTs individually. Each BBT MUST:

-   Satisfy the ABBM rules and standalone task-package contract.
-   Reference a `VALIDATED` HBP ISH.
-   Reference the applicable authorization.
-   Enter state `CREATED`, not `DISPATCHED`.
-   Retain its source-plan and plan-unit provenance where PTD is used.

### 13.5 Idempotency

Generation MUST be idempotent. The same
`(hbp_id, ish, decomposition_key)` MUST NOT create duplicate BBTs.

### 13.6 Atomicity and partial failure

Generation is atomic per BBT. If a batch partially fails, successful
BBTs remain recorded and failed items are individually reported.
Retrying MUST NOT duplicate successful BBTs.

### 13.7 Execution separation

Creation does not imply dispatch, assignment, execution readiness, or
completion. Those actions belong to the separate Build Branch execution
lifecycle.

------------------------------------------------------------------------

## 14. Dependency tracking, invalidation, and update semantics

### 14.1 Declared dependency tracking

The binding and dependency graphs monitor declared source, binding,
plan-unit, model, policy, and prerequisite relationships.

The system MUST NOT claim complete change detection for dependencies it
has not registered or cannot observe.

### 14.2 Input-State Hash

The ISH MUST be computed deterministically over all material inputs that
affect the HBP, including:

-   ABBM identifier and version.
-   Derivation mode and policy versions.
-   Bound source artifact versions and selected source content.
-   User inputs and explicit defaults.
-   Plan structure and selected plan-unit identities and content.
-   Binding definitions and selectors.
-   Context inheritance decisions.
-   Dependency declarations.
-   Decomposition policy and relevant task-generation inputs.

Implementations MAY use separate hashes for the whole HBP, plan units,
task candidates, and generated task inputs to support precise
invalidation. Any such hashes MUST have documented semantics and MUST
NOT weaken the overall HBP integrity check.

### 14.3 Change detection

A relevant dependency change includes:

-   SA `version_hash` change.
-   Binding or selector edit.
-   User input change.
-   ABBM or applicable policy version change.
-   Material change to a selected plan unit.
-   Change to inherited context.
-   Change to a declared dependency or prerequisite definition.

### 14.4 HBP invalidation

A material dependency change causes an ISH mismatch and transitions the
affected HBP to `STALE`. User validation is invalidated. Revalidation is
required before new authorization.

### 14.5 Granular invalidation

Where the implementation maintains reliable unit-level hashes and
dependency edges, it SHOULD identify the affected plan units and task
candidates rather than treating every unrelated unit as changed.

Granular invalidation MUST be conservative: if impact cannot be
determined reliably, the system MUST invalidate the broader affected
scope.

### 14.6 Existing BBT invalidation

Dependent BBTs are marked `STALE`; their specifications and execution
state are not silently mutated.

A change to one stage SHOULD NOT stale unrelated BBTs unless a declared
shared dependency or policy change affects them.

### 14.7 BBT update and regeneration

A BBT update does not overwrite its prior specification. Re-generation
is an explicit, authorized action producing a new BBT against the new
validated ISH. The prior BBT is retained and linked as superseded where
applicable.

### 14.8 In-flight tasks

In-flight BBTs are never silently replaced, withdrawn, or mutated. Any
proposed replacement is recorded as a new task with an explicit
supersession relationship. The execution system remains responsible for
handling active work safely.

### 14.9 Source changes outside observed dependencies

If a source cannot provide reliable change signals, the system MUST
disclose that limitation. It SHOULD support explicit refresh or re-check
operations. It MUST NOT represent an unobserved source as continuously
monitored.

------------------------------------------------------------------------

## 15. RORG integration and context access

### 15.1 Read-only source access

HBP source context is resolved through RORG under read-only access, or
through another explicitly approved read-only source adapter where the
architecture permits it.

### 15.2 Change signals

RORG provides dependency-change signals for supported repository or URL
sources. Those signals feed the invalidation rules in §14.

### 15.3 Task-scoped grants

BBT execution accesses required source context through task-scoped
grants. Agents MUST NOT receive raw PATs or other reusable credentials.

### 15.4 Credential boundary

The RORG credential model remains the security boundary. Planner,
Validator, Generator, and Executor are consumers of approved access
capabilities and MUST NOT independently persist or expose source
credentials.

### 15.5 Access failure

A source access failure MUST be reported with the affected artifact,
requested operation, and failure category. The system MUST NOT
substitute unrelated or stale content without explicit disclosure and
policy authorization.

------------------------------------------------------------------------

## 16. Provenance, audit, and retention

### 16.1 Provenance chain

For GCD:

`ABBM version → Source artifacts → Bindings → HBP(ISH) → Validation(ISH) → Authorization(ISH) → BBT(generation ISH)`

For PTD:

`ABBM version → PPA and SCAs → Recognized plan structure → Selected plan units → Bindings and inheritance → HBP(ISH) → Validation(ISH) → Authorization(ISH) → BBT(generation ISH)`

### 16.2 Required BBT provenance

Every PTD-generated BBT MUST be traceable to:

-   Primary plan artifact identity and exact version.
-   Source locator for the originating plan unit.
-   Programme, phase, stage, or other plan-unit identity and hierarchy.
-   Supporting context artifacts and versions used.
-   ABBM identifier and version.
-   HBP identifier and generation ISH.
-   Relevant bindings and inherited context.
-   Dependency and decomposition policy versions.
-   User authorization record.
-   Generation event and resulting BBT identity.

### 16.3 Append-only events

State transitions MUST be recorded as append-only events:

`{entity, from, to, ish, actor, timestamp, reason, correlation_ref}`

Implementations MAY add event fields but MUST preserve the audit
semantics.

### 16.4 Retention

Superseded HBPs and BBTs are retained and MUST NOT be silently deleted
as part of update or regeneration.

### 16.5 Reproducibility

The system SHOULD retain sufficient versioned inputs and derivation
metadata to explain and, where source access permits, reproduce why a
particular BBT was generated.

------------------------------------------------------------------------

## 17. Error handling

### 17.1 Unbindable required slot

An unbindable required slot leaves the HBP in `DRAFT` or an equivalent
non-valid state. A slot-level error is surfaced.

### 17.2 Unreadable source

An unreadable or unavailable source is reported. The Planner MUST NOT
claim content inspection or derive unsupported details from it.

### 17.3 Ambiguous primary plan

If the primary plan is unclear or competing sources claim authority,
derivation is blocked pending user clarification.

### 17.4 Ambiguous plan structure

Uncertain stage boundaries, parent relationships, or identifiers are
surfaced as recognition deficiencies. The system MUST NOT silently
invent a definitive hierarchy.

### 17.5 Conflicting context

Conflicting primary and supporting context is reported with source
references. It is resolved only by an explicit authority rule or user
decision.

### 17.6 Missing execution prerequisite

The candidate or BBT records the unresolved prerequisite and its effect.
The task MUST NOT be presented as execution-ready when the prerequisite
is unsatisfied.

### 17.7 Decomposition failure

If a selected unit cannot be decomposed into compliant tasks under the
authorized policy, no invalid BBT is generated. The failure is reported
against the affected unit.

### 17.8 Stale authorization

An authorization attempt against a stale ISH is rejected with the reason
and current state.

### 17.9 Partial generation failure

Per-BBT atomicity and idempotency apply. Successful items are retained;
failed items are reported and may be retried without duplication.

------------------------------------------------------------------------

## 18. Acceptance criteria

An ABBM v2 implementation is acceptable only when the following criteria
are demonstrated.

### 18.1 General derivation

1.  Given arbitrary external context, a compliant HBP can be derived,
    validated, authorized, and decomposed into at least one compliant
    BBT.
2.  Required unbound information remains explicit and blocks compliance.
3.  Every generated BBT is independently understandable within its
    declared scope and prerequisites.

### 18.2 Plan-to-task derivation

4.  Given a supported multi-phase plan, the system can recognize and
    represent its programme, phase, stage, or other declared plan-unit
    hierarchy.
5.  The system can derive a task from one individually selected stage.
6.  The system can derive tasks from a selected subset of stages without
    requiring generation of every stage in the plan.
7.  The system can apply a declared phase-level or programme-level
    decomposition policy.
8.  Ambiguous plan boundaries, missing identifiers, and conflicting
    source statements are surfaced rather than silently resolved.
9.  Each generated PTD task identifies its exact originating plan unit
    and source version.
10. A task derived from a stage contains or references the relevant
    inherited context and explicit prerequisites needed for independent
    execution.

### 18.3 Dependencies and readiness

11. Hierarchy and execution dependencies are represented separately.
12. Dependencies are explicit and are never silently inferred.
13. Unresolved execution prerequisites are represented accurately and do
    not create false execution-readiness claims.
14. Readiness classifications and their supporting evidence are
    available for each selected unit or candidate.
15. A stage that is too broad for the selected decomposition policy is
    flagged for decomposition or clarification.

### 18.4 Validation and authorization

16. HBP validation is bound to a specific ISH.
17. Any material dependency change invalidates the applicable
    validation.
18. No BBT is created without an explicit authorization recorded against
    the current validated ISH and selected generation scope.
19. Authorization against a stale ISH is rejected.

### 18.5 Generation and updates

20. Generation is idempotent and does not duplicate a BBT for the same
    HBP, ISH, and decomposition key.
21. Partial generation failure preserves successful BBTs and permits
    safe retry.
22. Generated BBTs enter `CREATED`, not `DISPATCHED`.
23. Source changes mark affected derived objects stale without silently
    mutating existing BBT specifications or execution state.
24. Unrelated BBTs are not invalidated unless a declared shared
    dependency or policy change affects them.
25. Re-generation creates a new traceable task and retains the
    superseded task.

### 18.6 Security and provenance

26. Every BBT is traceable to the exact source versions, bindings, HBP
    ISH, authorization, and generation event that produced it.
27. Source access is read-only.
28. Execution context is provided through task-scoped grants; raw source
    credentials are not exposed to agents.
29. The system discloses sources for which change monitoring is
    unavailable or incomplete.
30. The derivation contract remains independent of any specific agent,
    AI provider, planning methodology, or execution platform.

------------------------------------------------------------------------

## 19. Out of scope

19.1 Execution semantics of BBTs beyond creation in a non-executing
state.\
19.2 Build Branch workflow engine internals and orchestration.\
19.3 Agent registration, capability assessment, assignment, and role
management.\
19.4 Write access to source repositories or source artifacts.\
19.5 A mandatory plan-authoring format or methodology.\
19.6 A prescribed user-interface design.\
19.7 Automatic approval of source conflicts, missing requirements, or
inferred dependencies.\
19.8 Silent mutation or replacement of existing or in-flight BBTs.

------------------------------------------------------------------------

## 20. Version 1 continuity and change classification

This section identifies how the v1 specification is carried forward.

### 20.1 Preserved v1 contracts

The following v1 principles are preserved:

-   The source-artifact, abstract-model, hybrid-plan, binding, ISH,
    dependency, BBT, and provenance concepts.
-   The lifecycle separation between derivation, user validation,
    authorization, and generation.
-   The two user-controlled gates.
-   No BBT creation before explicit authorization.
-   Explicit bindings and no silent inference of required slots.
-   Declared dependencies.
-   Stale-state invalidation and mandatory revalidation.
-   BBT retention rather than in-place mutation.
-   Idempotent generation.
-   Per-BBT atomicity during partial generation failure.
-   Creation in a non-executing state.
-   Read-only source access and task-scoped grants.
-   Append-only audit events and traceable provenance.

### 20.2 Extensions

The following are extensions to support PTD:

-   Primary Plan Artifact and Supporting Context Artifact roles.
-   Plan structure, plan units, source locators, and stable plan-unit
    identity.
-   Plan recognition and explicit plan-unit selection.
-   Separate hierarchy and dependency graphs.
-   Derivation dependencies versus execution prerequisites.
-   Context inheritance rules.
-   Stage-level and other plan-unit decomposition.
-   Standalone BBT package contract.
-   Derivation-readiness classifications.
-   Selective generation and candidate review.
-   More granular change detection and invalidation.
-   PTD-specific provenance and acceptance criteria.

### 20.3 Clarifications

The following clarify v1 behavior:

-   A source sequence or hierarchy does not automatically establish an
    execution dependency.
-   A created BBT is not necessarily execution-ready.
-   Context references must identify exact versions or otherwise
    disclose mutable-source limitations.
-   A task may be created with explicitly recorded outstanding execution
    prerequisites only where policy permits; this does not waive package
    completeness.
-   The system may use AI-assisted recognition, but uncertain
    interpretation must be surfaced and must not be represented as
    source fact.
-   Validation and authorization remain separate, and authorization is
    scoped to the exact validated HBP state and generation selection.

### 20.4 Compatibility

An implementation upgrading from v1 SHOULD preserve existing v1 records,
identifiers, provenance, and state history.

Where a v1 data structure cannot represent a v2 distinction, the
implementation MUST use an explicit migration or compatibility mapping.
It MUST NOT silently reinterpret historical records as if they had been
created under v2 semantics.

No existing v1 contract is considered removed merely because v2
introduces a more detailed model. Any future removal or incompatible
change requires an explicit versioned decision.

------------------------------------------------------------------------

## Appendix A. Illustrative PTD example

Given a primary plan:

``` text
Programme: Repository Modernization
  Phase A: Foundation
    Stage A1: Establish repository conventions
    Stage A2: Define module boundaries
  Phase B: Implementation
    Stage B1: Implement core module
    Stage B2: Integrate modules
    Stage B3: Validate integration
```

Supporting context includes repository documentation, coding standards,
and an architecture specification.

The operator selects Stage B2.

The Planner:

1.  Identifies the exact PPA version and Stage B2 source locator.
2.  Maps Stage B2 and relevant inherited Phase B and programme context
    into the ABBM.
3.  Identifies any explicitly declared Stage B1 outputs required by B2.
4.  Records supporting context references and their versions.
5.  Assesses whether B2 is sufficiently bounded and specified.
6.  Produces a task candidate with objective, scope, instructions,
    deliverables, acceptance criteria, prerequisites, validation
    evidence, and reporting requirements.
7.  Reports unresolved information and readiness.
8.  Materializes the HBP and computes its ISH.

The Validator checks the HBP and task candidate. The user reviews and
validates that exact HBP state. The user then authorizes generation for
Stage B2. The Generator creates one BBT in `CREATED` state, with
provenance linking it to the exact plan version and Stage B2.

If Stage B2 or a declared supporting dependency later changes, the
applicable HBP and BBT are marked stale. The original BBT remains
unchanged. A new validated and authorized generation produces a new BBT
linked to the superseded one.

------------------------------------------------------------------------

## Appendix B. Normative interpretation

The terms **MUST**, **MUST NOT**, **REQUIRED**, **SHOULD**, **SHOULD
NOT**, and **MAY** are to be interpreted as normative requirement
levels:

-   **MUST / MUST NOT / REQUIRED:** mandatory for conformance.
-   **SHOULD / SHOULD NOT:** recommended; deviations require a reasoned
    implementation decision.
-   **MAY:** optional.

Where this specification permits implementation choice, the
implementation MUST preserve the stated security, traceability,
validation, authorization, and task-completeness guarantees.
