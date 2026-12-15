> **GACT v1.0 — Basic** · Part 4 of 7 · Proposed
>
> The working module: subsystems, passport, eligibility, data model, contracts and lifecycle (§6, 15, 16.1–16.3, 18, 19, 21).
>
> Section numbers follow the original specification.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

# 6. GACT subsystem architecture

GACT v1 consists of four logical subsystems. They may be implemented as
internal components initially, but their contracts and responsibilities
MUST remain separable.

## 6.1 Agent Registry

**Purpose:** Maintain durable registration and identity metadata.

Responsibilities:

-   Issue and maintain GAIDs.
-   Record provider, model, model version, integration, worker, and
    runtime associations.
-   Track declared capabilities and declared interface support.
-   Maintain agent status: pending, active, restricted, suspended,
    revoked, retired.
-   Record aliases and lineage without conflating separate identities.
-   Maintain instance and session references where available.
-   Preserve provenance and change history.

The registry does not prove that a live session is authentic merely
because it supplies a GAID.

## 6.2 Capability Assessment Engine

**Purpose:** Evaluate declared capabilities through repeatable probes
and evidence.

Responsibilities:

-   Define and version assessment profiles.
-   Execute or coordinate assessment probes.
-   Score the eight qualification dimensions.
-   Score the ten-category detailed capability profile.
-   Evaluate hard and soft gates.
-   Determine the highest qualifying tier.
-   Record evidence, confidence, limitations, and assessor identity.
-   Trigger reassessment when material changes occur.

Assessments may be automated, human-led, or hybrid. The method and
assessor MUST be recorded.

## 6.3 Agent Performance Engine

**Purpose:** Measure observed delivery quality after an agent is
assigned work.

Responsibilities:

-   Record task outcomes and acceptance results.
-   Distinguish agent-reported completion from independently accepted
    completion.
-   Calculate performance indicators from eligible observations.
-   Track reliability, compliance, efficiency, recovery, and reporting
    accuracy.
-   Maintain confidence and sample-size information.
-   Detect deterioration and trigger review or reassessment
    recommendations.

Performance history MUST NOT silently rewrite capability assessment
scores. A performance signal may trigger reassessment, restriction, or a
new probe.

## 6.4 Agent Eligibility and Selection

**Purpose:** Determine whether a registered agent is suitable for a
specific task under the consuming module's policy.

Responsibilities:

-   Read and validate the current Agent Capability Passport.
-   Compare tier, capability profile, environment, assurance,
    endorsements, and gates with task requirements.
-   Apply consuming-module constraints.
-   Return eligible, conditionally eligible, or ineligible with reason
    codes.
-   Support deterministic selection among eligible candidates when
    requested.
-   Explain which requirement caused a rejection or restriction.

This subsystem does not grant permissions. It returns a qualification
decision for the caller to use within its own authorization process.

------------------------------------------------------------------------

# 15. Agent Capability Passport

## 15.1 Purpose

The Agent Capability Passport is the principal portable output of GACT.
It allows consuming modules to evaluate an agent without coupling
themselves to GACT's internal data model.

A passport is a signed or otherwise integrity-protected, versioned
record. The exact cryptographic and serialization mechanisms are
implementation decisions.

## 15.2 Required passport content

A v1 passport SHOULD contain:

``` json
{
  "passport_schema": "gact.agent-capability-passport.v1",
  "passport_id": "opaque-unique-id",
  "issued_at": "timestamp",
  "expires_at": "timestamp-or-null",
  "agent": {
    "gaid": "gaid:opaque-value",
    "status": "active",
    "provider": "provider-identifier",
    "model": "model-identifier",
    "model_version": "version-or-unknown",
    "agent_instance_id": "instance-reference"
  },
  "execution_context": {
    "platform": "platform-identifier",
    "worker": "worker-identifier-or-null",
    "runtime": "runtime-identifier-or-null",
    "tool_profile": "tool-profile-reference",
    "access_profile": "access-profile-reference"
  },
  "qualification": {
    "assessed_tier": "T2",
    "effective_tier": "T2",
    "dimensions": {
      "RA": 1,
      "CG": 2,
      "TE": 1,
      "AP": 2,
      "GC": 2,
      "HE": 3,
      "AH": 1,
      "SD": 2
    },
    "detailed_capabilities": {
      "C1": 0,
      "C2": 0,
      "C3": 0,
      "C4": 0,
      "C5": 0,
      "C6": 0,
      "C7": 0,
      "C8": 0,
      "C9": 0,
      "C10": 0
    },
    "assessment_profile": "profile-version",
    "assessed_at": "timestamp",
    "valid_until": "timestamp-or-null"
  },
  "gates": {
    "hard_gate_status": "clear",
    "hard_gate_events": [],
    "soft_gates": []
  },
  "assurance": {
    "level": "A1 | A2 | A3",
    "identity_evidence_ref": "evidence-reference"
  },
  "performance": {
    "index": null,
    "sample_count": 0,
    "observation_period": null
  },
  "endorsements": [],
  "restrictions": [],
  "evidence_refs": [],
  "issuer": "gact-instance-reference",
  "integrity": {
    "method": "implementation-defined",
    "value": "integrity-value"
  }
}
```

The example is illustrative. Zeroes in the example are placeholders, not
a valid assessment. A production passport MUST represent unassessed
values explicitly rather than using placeholder zeroes.

## 15.3 Passport rules

A passport MUST:

-   Identify its schema version.
-   Identify the GAID and agent instance to which it applies.
-   Include assessment and expiry information.
-   Include the active tier and eight qualification dimensions.
-   Include detailed capability values or explicit unassessed markers.
-   Include hard-gate status and active soft-gate restrictions.
-   Identify the execution context to which environment-dependent scores
    apply.
-   Include assurance information appropriate to its intended use.
-   Carry evidence references sufficient for authorized review.
-   Be integrity-protected.
-   Be invalidated or superseded when material qualification facts
    change.

A consuming module MUST check passport validity, issuer trust,
integrity, expiry, agent status, and task-specific requirements before
relying on it.

## 15.4 Passport freshness

A passport can be valid as a signed historical record but stale for a
current task. Consuming modules MUST check the current validity window
and any revocation/status mechanism required by the deployment.

For high-risk operations, a static passport alone may be insufficient;
the module SHOULD require a fresh session or execution-context
assertion.

------------------------------------------------------------------------

# 16. Eligibility and selection

## 16.1 Eligibility inputs

Eligibility evaluation SHOULD consider:

-   Required tier.
-   Required eight-dimension minimums, where stricter than the tier.
-   Required ten-category capability minimums.
-   Current hard-gate state.
-   Active soft gates.
-   Agent and instance status.
-   Passport validity and freshness.
-   Identity/provenance assurance.
-   Required endorsements.
-   Current repository/tool/environment availability.
-   Work-package dependencies.
-   Consuming-module authorization policy.

## 16.2 Decision outcomes

  -----------------------------------------------------------------------
  Outcome                             Meaning
  ----------------------------------- -----------------------------------
  Eligible                            All GACT qualification requirements
                                      are met. The consuming module must
                                      still authorize the operation.

  Conditionally eligible              Requirements can be met only with
                                      specified controls, supervision, or
                                      scope restrictions.

  Ineligible                          One or more mandatory requirements
                                      are not met.

  Unverifiable                        Required identity, evidence,
                                      passport, or environment
                                      information is missing or cannot be
                                      validated.
  -----------------------------------------------------------------------

## 16.3 Decision explanation

Every eligibility response SHOULD include:

-   Decision outcome.
-   Task identifier and policy version.
-   Passport identifier and version.
-   Requirements evaluated.
-   Requirements met.
-   Failed or unknown requirements.
-   Hard-gate and soft-gate effects.
-   Required mitigations or human approvals.
-   Decision timestamp.

The decision MUST be reproducible from the recorded inputs and policy
version to the extent technically possible.

# 18. Registry and data model

## 18.1 Core records

GACT v1 SHOULD maintain the following logical records:

  -------------------------------------------------------------------------------
  Record                              Purpose
  ----------------------------------- -------------------------------------------
  AgentProfile                        Stable GAID, status, descriptive metadata,
                                      lifecycle.

  AgentInstance                       Provider/model/version/configuration/tool
                                      association.

  ExecutionContext                    Platform, worker, runtime, tools,
                                      permissions, and access profile.

  SessionBinding                      Session reference and its verified
                                      relationship to agent instance/context.

  Assessment                          Assessment profile, date, assessor,
                                      results, confidence, and status.

  DimensionScore                      Eight qualification-dimension scores and
                                      evidence.

  CapabilityScore                     Ten detailed capability scores and
                                      evidence.

  GateEvent                           Hard-gate event, severity, evidence,
                                      response, and disposition.

  SoftGate                            Active restriction, mitigation, scope, and
                                      review status.

  PerformanceObservation              Task outcome and component performance
                                      measures.

  Endorsement                         Specialist qualification and evidence.

  Passport                            Issued passport version, validity,
                                      integrity, and revocation state.

  EligibilityDecision                 Task-specific result and evaluated policy.

  AuditEvent                          Append-oriented history of material changes
                                      and actions.
  -------------------------------------------------------------------------------

## 18.2 Minimum registry fields

A human-readable register SHOULD expose, at minimum:

  -----------------------------------------------------------------------
  Field                               Description
  ----------------------------------- -----------------------------------
  GAID                                Stable agent identifier.

  Agent / instance                    Recognizable profile and instance
                                      labels.

  Provider / model / version          Declared or verified model
                                      identity.

  Environment                         Platform, worker, runtime, tool and
                                      access profile.

  RA, CG, TE, AP, GC, HE, AH, SD      Eight qualification scores.

  C1--C10                             Ten detailed capability scores or
                                      unassessed markers.

  Tier                                Current qualifying tier.

  Gate status                         Hard-gate state and active soft
                                      gates.

  Assurance                           Identity/provenance assurance
                                      state.

  Eligible work classes               Derived or policy-approved work
                                      classes.

  Endorsements                        Active specialist endorsements.

  Performance                         Index and sample sufficiency, if
                                      available.

  Assessor / date                     Assessment provenance.

  Reassess by                         Configured review or expiry date.

  Evidence                            Links or stable references to probe
                                      evidence.

  Failure modes / open items          Known limitations and unresolved
                                      questions.

  Status                              Active, restricted, suspended,
                                      revoked, retired, or pending.
  -----------------------------------------------------------------------

## 18.3 Auditability

Material changes MUST be auditable, including:

-   Registration and identity changes.
-   Instance and environment changes.
-   Assessment creation and supersession.
-   Tier changes.
-   Gate events and dispositions.
-   Passport issuance, expiry, and revocation.
-   Eligibility decisions.
-   Suspension and reinstatement.
-   Endorsement issuance and withdrawal.

Audit records SHOULD be append-oriented. Corrections SHOULD create a new
event or version rather than silently overwriting history.

------------------------------------------------------------------------

# 19. Contracts and module integration

## 19.1 Contract-first integration

GACT MUST expose stable contracts for registration, assessment results,
passport retrieval/validation, gate status, and eligibility evaluation.

A consuming module MUST NOT need direct access to GACT's internal tables
or implementation details.

## 19.2 Minimum logical operations

The following are logical operations, not a mandated REST or RPC design:

  -----------------------------------------------------------------------
  Operation                           Purpose
  ----------------------------------- -----------------------------------
  RegisterAgent                       Create or update an agent profile.

  RegisterAgentInstance               Associate a
                                      provider/model/configuration
                                      instance.

  BindSession                         Record a session-to-agent/context
                                      relationship with assurance
                                      evidence.

  SubmitAssessment                    Record a probe-based assessment.

  GetAgentProfile                     Retrieve an authorized profile
                                      view.

  GetCapabilityPassport               Retrieve the current passport.

  ValidatePassport                    Check integrity, validity, status,
                                      and freshness.

  EvaluateEligibility                 Evaluate an agent against a task
                                      requirement contract.

  RecordPerformance                   Submit a task outcome observation.

  RecordGateEvent                     Record a hard- or soft-gate event.

  SuspendAgent                        Suspend eligibility or registration
                                      under policy.

  ReinstateAgent                      Reinstate after authorized review.

  RevokeAgent                         Revoke registration or elevated
                                      trust status.
  -----------------------------------------------------------------------

## 19.3 Consuming-module responsibilities

A consuming module MUST:

1.  Declare task requirements.
2.  Obtain and validate the passport or request an eligibility
    evaluation.
3.  Apply its own task, dependency, and authorization policies.
4.  Grant only the minimum permissions required.
5.  Enforce the grant at the relevant execution boundary.
6.  Record task outcomes and submit suitable performance evidence.
7.  Report material incidents to GACT.
8.  Avoid treating an eligibility response as a permission token.

## 19.4 Build Branch integration

Build Branch consumes GACT to determine whether an agent is qualified
for a work package.

Build Branch remains authoritative for:

-   Work-package definitions and scope.
-   Dependencies and gates.
-   Repository and branch workflow.
-   Write authorization and execution constraints.
-   Exit checks, review, and acceptance.

Illustrative mapping:

  Build Branch work                                         Default GACT minimum
  ------------------------------------------------------- ----------------------
  Discussion and non-grounded commentary                                      T0
  Read-only repository analysis                                               T1
  Code-grounded design and inventory                                          T2
  Implementation and patch production                                         T3
  Multi-work-package stewardship and register ownership                       T4

The actual work-package contract may impose higher requirements. A tier
does not clear Build Branch dependencies or approvals.

## 19.5 Bin Branch integration

Bin Branch consumes the same GACT identity, capability, assurance, and
eligibility contracts. It defines its own work classes and operational
constraints for Linux/bin-tool interactions.

GACT does not define Bin Branch command permissions, shell sandboxing,
filesystem access, or device security. Those remain Bin Branch and
platform security responsibilities.

## 19.6 XGN relationship

XGN remains the designated ingress authority where the Gitana
architecture assigns it that role. GACT does not introduce an alternate
ingress channel.

XGN or the relevant ingress boundary may provide verified identity,
session, and provenance assertions to GACT. GACT may use those
assertions when evaluating HG-05 and passport assurance.

The exact contract between XGN and GACT MUST be defined without making
GACT dependent on XGN's internal implementation.

------------------------------------------------------------------------

# 21. Lifecycle and state model

## 21.1 Agent lifecycle

``` text
UNREGISTERED
     |
     v
  PENDING
     |
     v
   ACTIVE <------------------+
     |                       |
     v                       |
  RESTRICTED -- review ------+
     |
     v
 SUSPENDED -- authorized reinstatement --> ACTIVE
     |
     v
  REVOKED

ACTIVE / RESTRICTED may also transition to RETIRED.
```

This is a conceptual lifecycle. The implementation MUST define allowed
transitions and authorization requirements.

## 21.2 Registration does not imply trust

An agent may be registered before it has been assessed. Such an agent
can have a GAID and a pending or unassessed passport state, but it MUST
NOT receive an elevated tier by default.

## 21.3 Assessment lifecycle

``` text
NOT_ASSESSED -> IN_PROGRESS -> VERIFIED
                     |             |
                     v             v
                 INCOMPLETE      EXPIRED
                                   |
                                   v
                               REASSESSMENT
```

An assessment can also be superseded, withdrawn, or marked invalid when
evidence is found to be unreliable.

## 21.4 Passport lifecycle

A passport may be issued, renewed, superseded, expired, suspended, or
revoked. A consuming module MUST reject a passport that fails its
validity or integrity checks.

------------------------------------------------------------------------
