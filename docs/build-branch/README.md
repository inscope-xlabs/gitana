Build Branch — README

> **Stages (§4) and roadmap (§7) closed (D-08, 2026-12-13).** The only implementation pathway is the
> [Build Branch unified pilot](../../bbranch/docs/pilot/README.md). See [plan closure](../../bbranch/docs/pilot/plan-closure.md).
> Where §5 or §10 refers to the POC or addendum scope, read the unified pilot.

Status: Proposed baseline v3.0 · POC and addendum plans closed (D-08)
Target: Self-contained Android module within the Gitana application
Primary repository provider: GitHub
Execution model: Local, remote, IDE-based, or custom AI agents

This README is written for developers and agentic assistants. Agent‑relevant instructions are marked [AGENT] so they can be located deterministically. All design references point to the v3 specification, the minimum end‑to‑end POC plan, and the POC addendum plan (as a plan, not as execution results).

---

1. What Build Branch is (v3)

Build Branch is a repository‑backed, disposable task execution environment that provisions, configures, hands off, monitors, validates, and collects work performed by autonomous or human‑supervised agents. It is agent‑agnostic, contract‑driven, and designed for repeatable, isolated, observable, and enforceable task execution. A Git branch is the initial execution workspace and delivery mechanism; it is not the product itself. The task contract defines the work. The execution manager coordinates its lifecycle. The Agent Execution Interface enables interoperability. The enforcement layer establishes trust.

1.1 Product objectives (v3 §1.2)

Build Branch MUST:

· Turn an operator‑defined objective into a validated, machine‑readable task.
· Provision a disposable, reproducible repository workspace.
· Hand the task to a compatible agent through a documented interface.
· Permit different agent vendors and execution environments without changing the task contract.
· Track execution, delivery, and repository state independently.
· Enforce task policy outside agent‑authored instructions.
· Support pause, resume, cancellation, timeout, retry, and recovery.
· Collect, validate, and preserve deliverables before workspace destruction.
· Provide a comprehensible operator experience and an auditable lifecycle.
· Avoid requiring the Android application to host or execute the AI agent.

1.2 Design principles (v3 §1.4)

Contract before integration · Policy before execution · Least privilege · Immutable operator‑approved task definition · Independent authorities for independent state domains · Agent/vendor neutrality · Idempotent operations · Explicit failure and recovery behavior · Human control over consequential actions · Verifiable delivery and cleanup · Small, independently testable components.

---

2. Audience guide

Audience Start here Key sections
Developers §3 Architecture, §4 Core development process, §6 Coding standards, §7 Roadmap v3 logical components, POC stages, addendum plan
Agentic assistants §2 [AGENT] block, §5 Agent contract Invariants, safe operations, failure surfaces

[AGENT] Module facts

```yaml
module: build-branch
spec_version: v3.0
hosting_application: inscope-xlabs/gitana
android_module: ":bbranch"
package_root: com.inscopexlabs.gitana.bbranch
source_root: bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/
delivery_mode: outputs_only   # POC base; addendum extends to structured_text_v1 and unified_diff_v1 patch delivery
core_concepts:
  - BuildTaskContract (BTC)
  - disposable_branch
  - agent_handoff
  - execution_manager
  - enforcement_layer
invariants:
  - contract_before_integration
  - policy_before_execution
  - immutable_approved_task
  - independent_state_domains
  - idempotent_operations
```

[AGENT] Treat the v3 specification as the normative source. The POC plan and addendum plan are implementation plans that must remain compatible with v3. Do not infer capabilities that are not present in v3 or in the active POC/addendum scope.

---

3. Architecture (v3 §3)

The system is organised into six logical components. These are responsibility boundaries, not a requirement to deploy six separate services or Android modules.

1. Build Branch Interface — task creation/editing, delivery‑mode selection, input attachment, configuration review, execution visibility, agent handoff initiation, artifact/PR presentation, approval and cleanup confirmation.
2. Task Contract Engine — generate and validate contracts, apply defaults, assign identifiers, freeze the approved task, validate compatibility, produce agent‑readable instructions, maintain schema/version.
3. Execution Manager — coordinate provisioning, handoff, execution, monitoring, delivery; persist job state; manage retries, backoff, leases, timeouts; coordinate pause/resume/cancel; reconcile local state with GitHub and agent reports; recover from process death and partial failure.
4. Agent Execution Interface (AEI) — standardised interface between Build Branch and any agent execution environment; adapters translate between the common contract and provider‑specific APIs/CLIs/IDE workflows.
5. Repository & Delivery Manager — branch provisioning, repository state, delivery retrieval.
6. Enforcement & Trust Layer — policy enforcement, audit, trust boundaries outside agent‑authored instructions.

3.1 Deployment boundary

The Android module is a coordinator and operator interface. Agent execution MAY occur on a local, remote, IDE‑based, or custom environment. The core module MUST communicate with external components through documented contracts or provider adapters. Provider‑specific behaviour MUST NOT leak into the core task model.

[AGENT] Do not place repository security enforcement or long‑running network workflows inside the Build Branch Interface. Those belong to the Enforcement & Trust Layer and the Execution Manager respectively.

---

4. Core development process

The implementation is organised as v3‑aligned POC stages, extended by the POC addendum plan. The addendum is a plan that fixes two concrete POC gaps (hardcoded output path, agent‑must‑have‑git assumption) and pulls a deliberate slice of the v3 BTC into the POC. It does not replace v3; it extends BTC fields additively.

4.1 Minimum end‑to‑end POC stages (base POC plan)

Stage Work Observable result
1 Package, model, state Feature package exists under :app; state model defined
2 Branch provisioning Real GitHub branch created; task files visible
3 Agent handoff Operator copies generated prompt to external agent
4 Discover and collect output Operator‑triggered refresh discovers outputs
5 Local storage Collected output stored in app‑private storage
6 Branch cleanup Task branch deleted after successful collection
7 Focused tests and runbook POC repeatable reliably

The POC explicitly excludes automated agent dispatch, multiple concurrent tasks, pull‑request delivery, merging, runtime sandboxing, backend services, webhooks, always‑on monitoring, remote artifact archive, production credential brokerage, task decomposition, advanced audit/analytics/policy engines, and the full v3 architecture. Do not expand scope during implementation.

4.2 POC addendum plan (reconciled with v3)

The addendum is revision 2 of the plan, reconciled with v3. It supersedes the implicit outputs/result.md path and the “agent must have git” assumption.

Addendum objectives:

· Guided task setup without hand‑writing JSON/YAML.
· Declared, typed, validated, first‑class deliverables expressed as a compatible extension of the v3 BTC.
· Delivery flexibility for agent capability tiers A and C, with C proven (`structured_text_v1` envelope and `unified_diff_v1` patch delivery for text-only agents with no shell, no filesystem, and no git).
· Safety: nothing touches the branch until validation passes; Gitana, not the agent, owns the write.

Addendum scope (included): BTC 1.1 extension (structured deliverables, policy paths, success criteria, transport, limits including `max_patch_bytes` / `max_patch_files`, inputs) with publish‑time validation; guided task‑setup wizard with templates, deliverable editor, capability picker, input attachments, and review step; contract‑driven provisioning with pinned baseline head SHA, durable task record, tier‑aware prompt builder, and two-phase (`PatchAdmissionService` + atomic `PatchApplicationService`) patch intake/review/application.

Note on trust boundaries (POC v2 §8): In-app patch validation verifies structural diff rules, path policy, baseline pinning, exact zero-fuzz context, and pinned lightweight content validators. It is **not** a substitute for protected CI or a trusted backend execution environment, and agent-claimed test results are never treated as verified facts.

Addendum priority order: task setup ease of use → contract correctness → delivery flexibility → safety.

4.3 BTC v3 → addendum mapping (additive, not parallel)

The v3 illustrative BTC has contract, task, repository, inputs, policy, execution, and delivery blocks. The addendum extends those blocks rather than adding parallel ones.

Addendum concept v3 location Treatment
deliverables[] delivery.required_artifacts Extended to accept objects (path, media_type, required, encoding, validation, max_bytes)
Policy paths policy Extended with approved/denied paths
Transport delivery Tier‑aware transport selection
Inputs inputs Attachments supported

[AGENT] BTC version is 1.1 (additive). Confirm with the v3 schema owner before Stage 1 completes. Map BTC fields onto the existing TaskContract / GeneralTaskContract model and record gaps.

---

5. Agent contract

[AGENT] Follow these rules when acting on the module.

1. Respect invariants. Never propose a mutation that bypasses the contract‑first, policy‑before‑execution model.
2. Contract is immutable after approval. Do not modify an operator‑approved task definition.
3. Independent state domains. Execution, delivery, and repository state MUST be tracked separately; do not collapse them into one status field.
4. Do not infer capabilities. If an operation is not in v3 or in the active POC/addendum scope, treat it as unavailable and report it.
5. Idempotency. Provisioning, commit, collection, and deletion carry stable operation IDs; retries must first check whether the original succeeded.
6. Safety before write. Nothing touches the branch until validation passes. Gitana owns the write, not the agent.
7. Failure surfaces. Expect and report: branch_not_found, contract_rejected, validation_failed, handoff_failed, collection_failed, cleanup_failed.
8. No scope expansion. Do not add automated dispatch, merging, webhooks, or full v3 architecture during the POC.

---

6. Coding standards (Android Kotlin)

The Coding Standards define three standards and seven stages. A file is classified against the standards and completes all stages of the requested standard, unless the instruction is scoped or a required stop applies. A standard is not met until every stage inside it is complete. Do not skip standards. Never regress a standard.

Standard 1 — Functional Correctness

· Stage 1 — Happy‑Path Logic: core behaviour with hardcoded/dummy data; no repository injection; no error handling.
· Stage 2 — State and Data Wired: real data via injected Repository; StateFlow/LiveData with sealed Loading | Success | Error | Empty; lifecycle‑aware collection.
· Stage 3 — Error and Edge‑Case Handling: all failure modes; try/catch around suspend calls; user‑visible feedback; edge cases (empty lists, pagination end, stale IDs, process death).

Standard 2 — Structural Quality

· Stage 4 — Async and Lifecycle Correctness: viewModelScope only; no GlobalScope/runBlocking on main; lifecycle‑aware flow collection; WorkManager for long work; SavedStateHandle for process death; no leaks; cancellation on exit.
· Stage 5 — Testability and Tests: constructor injection; interfaces for data sources; ViewModel tests with fake repository; unit tests for state transitions and repository mapping; UI tests for critical flows; injected dispatchers; no TODO() remaining.

Standard 3 — Maintainability and Hardening

· Stage 6 — Polish: KDoc on public classes/functions; lint/ktlint clean; no debug code; conventions followed.
· Stage 7 — Hardening (per Coding Standards): observability, safe‑to‑ship checks, and any remaining hardening requirements defined in the standards document.

[AGENT] When acting on a Kotlin file, classify the current standard and stage before writing code. Complete all stages of the requested standard unless the instruction is scoped or a required stop applies, re‑classifying after each stage. Cite the requirement (e.g., “Standard 1, Stage 3: retry on network error”) in commit messages or review comments.

---

7. Roadmap towards v3 completion

The roadmap is expressed as v3 areas with exit criteria. The POC and addendum close the minimum end‑to‑end slice; the remaining v3 areas follow.

Phase 0 — Baseline documentation (current)

· Status: README and docs/pol-info-1.md exist.
· Exit: Both documents are internally consistent and reference v3, POC plan, addendum plan, and Coding Standards.

Phase 1 — POC minimum end‑to‑end (base POC)

· Scope: Stages 1–7 from §4.1.
· v3 areas covered: branch provisioning, manual handoff, output collection, local storage, cleanup, separate state dimensions.
· Exit: POC succeeds when an operator can create a disposable GitHub task branch, hand the task to an independently authenticated external AI agent, receive and retain output, and delete the branch.

Phase 2 — Addendum slice (BTC 1.1 + guided setup)

· Scope: guided task‑setup wizard, structured deliverables, policy paths, success criteria, transport, limits, inputs, publish‑time validation, tier‑aware prompt builder, envelope‑mediated delivery for Tier C.
· v3 areas covered: BTC extension (additive), delivery flexibility, safety (Gitana owns the write).
· Exit: A text‑only agent (no shell, no filesystem, no git) completes a multi‑file task set up entirely through the Gitana UI.

Phase 3 — Contract engine hardening

· Scope: contract validation, compatibility checks, freeze semantics, agent‑readable instruction generation.
· v3 areas: §3.1.2 Task Contract Engine, §4 BTC.
· Exit: Every contract operation has documented pre/post‑conditions and listed failure modes.

Phase 4 — Execution Manager hardening

· Scope: retries, backoff, leases, timeouts, pause/resume/cancel, process‑death recovery, reconciliation with GitHub and agent reports.
· v3 areas: §3.1.3 Execution Manager.
· Exit: Execution state machine is fully specified with recovery behaviour for every transition.

Phase 5 — Agent Execution Interface (AEI)

· Scope: standardised adapter contract, capability declaration, handoff protocol, provider‑specific adapter boundaries.
· v3 areas: §6 AEI.
· Exit: At least one documented adapter, plus the manual copy/paste fallback, both conforming to the AEI contract.

Phase 6 — Enforcement & Trust Layer

· Scope: policy enforcement outside agent instructions, least privilege, short‑lived credentials, auditability.
· v3 areas: §3 Enforcement & Trust, §2.1 core release security.
· Exit: Policy enforcement is testable and independent of agent‑authored content.

Phase 7 — v3 sign‑off

· Scope: all v3 areas closed; POC/addendum follow‑ups evaluated.
· Exit: Every v3 requirement has a status of implemented or explicitly deferred with rationale. Decisions deferred after the POC (dedicated Gradle module, formal BTC profile, automated adapters, credential brokerage, pull‑request delivery) are resolved.

---

8. Open questions & risks (from the plans)

· Diverging from v3: mitigated by the addendum extending BTC fields additively; D6/D7 must be confirmed before Stage 1 completes.
· Agent envelope formatting: mitigated by a task‑specific skeleton in the prompt and correction prompts.
· Large envelopes on a phone: noted risk in the addendum plan.
· Credential handling: POC keeps the token in memory only; never log it, write it to task files, or include it in the agent prompt. The external agent must use its own GitHub authentication.

---

9. Glossary

Term Meaning (v3 / plans)
Build Task Contract (BTC) Canonical, versioned, machine‑readable definition of a task; interoperability boundary between Build Branch, adapters, repository tooling, and agents.
Disposable branch Short‑lived Git branch provisioned per task; the initial execution workspace and delivery mechanism, not the product itself.
AEI Agent Execution Interface; standardised boundary between Build Branch and any agent execution environment.
Execution Manager Coordinates provisioning, handoff, execution, monitoring, and delivery; persists job state.
Tier C agent Text‑only agent with no shell, filesystem, or git; proven via envelope‑mediated delivery in the addendum plan.
Outputs‑only delivery POC base delivery mode; addendum extends with envelope upload and validation.

---

10. Contributing

· Keep every change traceable to a v3 requirement or an explicit POC/addendum scope item.
· Update §4 (development process) when a POC stage or addendum item closes.
· Update §7 (roadmap) exit criteria when a phase closes.
· Classify Kotlin files against the Coding Standards before writing code; complete all stages of the requested standard unless scoped or a required stop applies.
· Do not add files or expand scope without registering the change against a v3 area or a documented POC/addendum decision.

[AGENT] When contributing, state the v3 requirement or POC/addendum scope item that the change satisfies, and the Coding Standard and stages you are completing. Do not reference POC execution results as design inputs; treat the addendum strictly as a plan reconciled with v3.
