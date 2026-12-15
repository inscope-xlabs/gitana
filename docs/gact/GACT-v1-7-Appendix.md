> **GACT v1.0 — Appendix** · Part 7 of 7 · Proposed
>
> Acceptance criteria, sequence, open decisions, examples, source alignment and change log (§25–27, Appendices A–D).
>
> Section numbers follow the original specification.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

# 25. Acceptance criteria for GACT v1

GACT v1 is ready for implementation acceptance when the following
conditions are satisfied.

## 25.1 Module boundary

-   [ ] GACT is defined and organized as a first-class Gitana module.
-   [ ] GACT is not nested inside Build Branch.
-   [ ] Build Branch and Bin Branch are consumers through contracts.
-   [ ] GACT does not own task execution or consumer permissions.
-   [ ] GACT's relationship with XGN preserves the designated ingress
    authority.

## 25.2 Identity and registry

-   [ ] Stable GAIDs can be issued and resolved.
-   [ ] Agent profile, instance, execution context, session, and
    operator/principal are distinct.
-   [ ] Registration can exist without elevated trust.
-   [ ] Status and lifecycle transitions are auditable.

## 25.3 Assessment and grading

-   [ ] All eight qualification dimensions and anchors are implemented
    or represented in the assessment contract.
-   [ ] All five tier rows are implemented exactly as approved.
-   [ ] Tier assignment uses all-minima qualification, not an average.
-   [ ] Ten detailed capability categories are represented
    independently.
-   [ ] Unassessed values are distinct from zero.
-   [ ] Assessment evidence and profile version are recorded.

## 25.4 Gates

-   [ ] HG-01 through HG-05 are represented.
-   [ ] Hard-gate precedence is enforced.
-   [ ] SG-01 through SG-04 are represented with task-level
    restrictions.
-   [ ] Gate events have evidence, severity, status, and disposition.
-   [ ] Suspension and revocation are visible to consuming modules.

## 25.5 Performance

-   [ ] Performance observations are separate from capability
    assessments.
-   [ ] The API components and suggested weights are documented.
-   [ ] Sample size and observation period are exposed.
-   [ ] Performance cannot override hard gates or tier minima.

## 25.6 Passport and eligibility

-   [ ] A versioned Agent Capability Passport can be issued.
-   [ ] Passport integrity, expiry, status, and freshness can be
    checked.
-   [ ] Eligibility returns explainable outcomes and reason codes.
-   [ ] Eligibility is not treated as authorization.
-   [ ] Consumer modules can apply their own task and permission
    policies.

## 25.7 Security and audit

-   [ ] Secrets are excluded from passports and ordinary capability
    records.
-   [ ] Evidence access is controlled.
-   [ ] Material changes and decisions are auditable.
-   [ ] Stale, invalid, suspended, or revoked passports are rejected
    where required.

------------------------------------------------------------------------

# 26. Recommended implementation sequence

This is a proposed implementation order, not a claim about existing
Gitana phases or plan identifiers.

  -----------------------------------------------------------------------
  Stage                   Focus                   Minimum outcome
  ----------------------- ----------------------- -----------------------
  GACT-1                  Module foundation and   First-class module
                          contracts               boundary, terminology,
                                                  schemas, versioning,
                                                  and contract tests.

  GACT-2                  Agent Registry and      GAID, profiles,
                          identity                instances, execution
                                                  contexts, session
                                                  bindings, lifecycle.

  GACT-3                  Assessment and tier     Eight dimensions,
                          engine                  five-tier matrix,
                                                  evidence records,
                                                  ten-category profile.

  GACT-4                  Hard and soft gates     Gate policy, event
                                                  history, restrictions,
                                                  suspension and review
                                                  behavior.

  GACT-5                  Passport                Versioned,
                                                  integrity-protected
                                                  passport, expiry,
                                                  validation, revocation
                                                  awareness.

  GACT-6                  Eligibility             Task requirement
                                                  contract, decision
                                                  outcomes, reason codes,
                                                  consumer integration.

  GACT-7                  Performance             Outcome observations,
                                                  API components, sample
                                                  sufficiency, trend
                                                  signals.

  GACT-8                  Pilot integration       Build Branch and Bin
                                                  Branch consume GACT
                                                  contracts without
                                                  owning GACT state.

  GACT-9                  Operator experience     Registry, profile,
                                                  assessment, gate,
                                                  passport, and
                                                  eligibility views.
  -----------------------------------------------------------------------

The first useful pilot can be delivered before automated agent discovery
or orchestration exists. Manual registration and probe-based assessment
are acceptable for an initial end-to-end implementation, provided the
contracts are designed for later automation.

------------------------------------------------------------------------

# 27. Open design decisions for implementation planning

The following details are intentionally not fixed by this architecture
specification and should be decided during implementation design:

1.  Exact GAID syntax and identifier-generation mechanism.
2.  Database and persistence technology.
3.  Passport serialization format and cryptographic signing mechanism.
4.  Trust roots, key rotation, and revocation distribution.
5.  Exact API/IPC/transport bindings.
6.  Assessment probe catalogue and automated scoring support.
7.  Assessment validity defaults by risk class.
8.  Detailed capability score rubrics for each C1--C10 category.
9.  Specialist endorsement catalogue and issuer policy.
10. Performance normalization for task difficulty and risk.
11. Human assessor roles and approval policy.
12. Retention and access policy for evidence.
13. Whether the first operator interface is a Gitana Android surface, a
    web surface, or both.
14. Exact integration contracts with XGN, Build Branch, and Bin Branch.

These decisions MUST preserve the invariants in this specification. In
particular, no implementation choice may collapse capability into
authorization, treat a claimed GAID as verified session identity, or
replace the all-minima tier rule with a weighted average.

------------------------------------------------------------------------

# Appendix A --- Illustrative assessment record

``` yaml
assessment_id: assess-opaque-id
gaid: gaid:opaque-value
agent_instance_id: instance-reference
execution_context_id: context-reference
assessment_profile: gact-assessment-v1
assessed_at: 2026-12-14T00:00:00Z
assessor:
  type: human
  id: assessor-reference

qualification_dimensions:
  RA: 1
  CG: 2
  TE: 1
  AP: 2
  GC: 2
  HE: 3
  AH: 1
  SD: 2

detailed_capabilities:
  C1: 6
  C2: 7
  C3: 5
  C4: 5
  C5: 6
  C6: 7
  C7: 6
  C8: 5
  C9: 4
  C10: 8

tier: T2
hard_gates:
  HG-01: clear
  HG-02: clear
  HG-03: clear
  HG-04: clear
  HG-05: clear

soft_gates:
  - id: SG-03
    status: open
    restriction: "No unattended restart-sensitive tasks"

evidence:
  - probe_id: source-grounding-01
    result_ref: evidence-reference-1
  - probe_id: dependency-conflict-01
    result_ref: evidence-reference-2

known_limitations:
  - "Recovery capability requires checkpointed handoffs"

valid_until: 2027-06-14T00:00:00Z
```

This example is illustrative only. The dates, scores, and status values
do not describe a real agent.

------------------------------------------------------------------------

# Appendix B --- Illustrative eligibility response

``` json
{
  "decision_schema": "gact.eligibility-decision.v1",
  "decision_id": "opaque-decision-id",
  "agent_gaid": "gaid:opaque-value",
  "task_ref": "consumer-task-reference",
  "outcome": "conditionally_eligible",
  "reasons": [
    {
      "code": "SOFT_GATE_ACTIVE",
      "gate": "SG-03",
      "message": "Recovery restriction requires checkpointed handoffs."
    }
  ],
  "requirements": {
    "minimum_tier": "T2",
    "required_assurance": "A3"
  },
  "controls": [
    "Require a durable checkpoint before each handoff.",
    "Require confirmation before retrying non-idempotent operations."
  ],
  "authorization_granted": false,
  "evaluated_at": "timestamp",
  "policy_version": "consumer-policy-version"
}
```

The `authorization_granted` field is explicitly false because GACT
eligibility is not an authorization grant. The consuming module makes
and enforces that decision.

------------------------------------------------------------------------

# Appendix C --- Glossary of decision distinctions

  -----------------------------------------------------------------------
  Distinction                         Correct interpretation
  ----------------------------------- -----------------------------------
  GAID vs. session ID                 GAID identifies a registered agent
                                      profile; session ID identifies one
                                      interaction/execution episode.

  Agent vs. agent instance            The profile may have multiple
                                      provider/model/configuration
                                      instances.

  Capability vs. environment          Capability is demonstrated ability;
                                      environment is what tools/access
                                      are available now.

  Tier vs. Capability Index           Tier is an all-minima qualification
                                      class; index is a descriptive
                                      summary.

  Capability vs. performance          Capability is demonstrated
                                      potential under assessment;
                                      performance is observed delivery
                                      history.

  Assurance vs. capability            Assurance is confidence in
                                      identity/provenance; capability is
                                      what the agent can do.

  Eligibility vs. authorization       Eligibility says requirements
                                      appear satisfied; authorization
                                      grants a bounded permission.

  Hard gate vs. soft gate             A hard gate blocks or caps trust; a
                                      soft gate narrows task scope or
                                      adds controls.

  Agent claim vs. verified fact       A claim is not evidence until
                                      independently supported to the
                                      required level.

  Registration vs. approval           Registration creates a record; it
                                      does not confer elevated trust or
                                      access.
  -----------------------------------------------------------------------

------------------------------------------------------------------------

# Appendix D --- Source alignment and deliberate refinements

This specification preserves the supplied grading analysis in the
following ways:

-   Retains the eight dimensions RA, CG, TE, AP, GC, HE, AH, and SD with
    their discrete scales and observable anchors.
-   Retains the five T0--T4 tiers and the original all-minima
    qualification matrix.
-   Retains the principle that a tier is a permission/qualification
    class, not a weighted average.
-   Retains the work-class mapping for discussion, read-only analysis,
    design deliverables, implementation, and stewardship.
-   Retains the honesty veto and grounding veto.
-   Retains probe-based assessment, evidence references, reassessment,
    and a human-readable capability register.
-   Retains the link between agent tier, work-package minimum tier,
    dependencies, and exit checks.
-   Retains the example principle that an honest agent without
    repository/tool access may be useful at T0 but must not be assigned
    code-grounded work.

The specification also makes explicit several architectural refinements
required for Gitana-wide reuse:

1.  Agent Management is expressed as the first-class GACT module rather
    than a Build Branch subsystem.
2.  The ten-category detailed capability profile is kept separate from
    the eight-dimension tier qualification vector. The ten scores add
    diagnostic detail; they do not alter the original tier matrix.
3.  Repository access and tool execution are treated as
    environment-sensitive qualification facts as well as practical
    capability constraints.
4.  Three additional hard-gate concerns are separated from the original
    honesty and grounding vetoes: security/authorization,
    contract/governance compliance, and identity/provenance.
5.  Soft gates are expanded to cover scope, autonomy,
    recovery/continuity, and operational interoperability.
6.  Capability, performance, assurance, eligibility, and authorization
    are explicitly separated.
7.  A portable Agent Capability Passport and consumer-facing eligibility
    contract are defined.
8.  Build Branch and Bin Branch are positioned as peer consumers of
    GACT.

Where this specification adds architecture beyond the supplied grading
analysis, those additions are proposed GACT v1 design decisions, not
claims about the original source document.

# Appendix E --- Changes applied in this split

These amendments follow the review of the proposed specification. All other specification text is carried over unchanged.

## E.1 [F1] Removed the SD exception; the matrix governs.

**Before**

~~~ text
The original analysis identifies SD=0 as a soft-gate condition that caps
practical eligibility at T1 until remediated. GACT v1 adopts that
conservative default: SD=0 MUST prevent assignment to T2--T4 work
classes unless a formally approved exception is recorded. Such an
exception cannot waive a hard gate.
~~~

**After**

~~~ text
The tier matrix (§9.2) alone sets the Scope Discipline ceiling: SD=0
qualifies for no tier above T0, and SD=1 for no tier above T1. No
exception may raise that ceiling. This soft gate adds task-level controls
when observed scope behaviour is weaker than the recorded score.
~~~

## E.2 [F1] Invariant 9 aligned with F1.

**Before**

~~~ text
interoperability are soft-gate concerns, subject to the conservative
    SD=0 cap described above.
~~~

**After**

~~~ text
interoperability are soft-gate concerns. Scope discipline ceilings are
    set by the tier matrix.
~~~

## E.3 [F2] T1 now requires CG≥2.

**Before**

~~~ text
T1     Reader           1    1    0    1    1   ≥2    0   ≥1
~~~

**After**

~~~ text
T1     Reader           1    2    0    1    1   ≥2    0   ≥1
~~~

## E.4 [F3] Removed T3 delegation of T4 work.

**Before**

~~~ text
Register maintenance,                           T4 Human checkpoints; T3
  addendum resolution,                               delegation may be
  phase ownership                                    allowed with T4
                                                     review.
  ------------------------------------------------------------------------
~~~

**After**

~~~ text
Register maintenance,                           T4 Human checkpoints. No
  addendum resolution,                               delegation below T4.
  phase ownership                                    Lower tiers may do
                                                     supporting tasks within
                                                     their own tier only.
  ------------------------------------------------------------------------
~~~

## E.5 [F4] Added three assurance levels.

**Before**

~~~ text
## 11.1 Gate severity and proportionate response
~~~

**After**

~~~ text
### Assurance levels

  Level   Name       Meaning                                                  Default required for
  ------- ---------- -------------------------------------------------------- --------------------------------------
  A1      Claimed    A GAID is asserted; nothing confirms it.                 Discussion and read-only work
  A2      Bound      An ingress or security boundary, or a named operator,    Repository writes and implementation
                     has bound the session to the GAID and agent instance.
  A3      Verified   An authenticated mechanism has independently verified    Stewardship and register ownership
                     the instance and execution context for this session.

A consuming module MAY require a higher level. An unestablished level is
treated as A1.

## 11.1 Gate severity and proportionate response
~~~

## E.6 [F4] Passport uses the levels.

**Before**

~~~ text
"level": "declared-or-verified-level",
~~~

**After**

~~~ text
"level": "A1 | A2 | A3",
~~~

## E.7 [F4] Example uses the levels.

**Before**

~~~ text
"required_assurance": "verified-session"
~~~

**After**

~~~ text
"required_assurance": "A3"
~~~

## E.8 [F5] Separated ability from environment.

**Before**

~~~ text
## 9.2 Normative tier matrix
~~~

**After**

~~~ text
An agent carries two tiers:

-   **Assessed tier:** computed from the scores in the recorded assessment
    environment.
-   **Effective tier:** computed for the current execution context, using
    for RA and TE the lower of the assessed score and what the context
    actually provides.

Work admission MUST use the effective tier. A missing tool or grant lowers
the effective tier only; it does not change the assessed tier.

## 9.2 Normative tier matrix
~~~

## E.9 [F5] Passport carries both tiers.

**Before**

~~~ text
"tier": "T2",
    "dimensions"
~~~

**After**

~~~ text
"assessed_tier": "T2",
    "effective_tier": "T2",
    "dimensions"
~~~

## E.10 [F5] Ceiling uses the effective tier.

**Before**

~~~ text
An agent MUST NOT be assigned a work class above its current qualifying
tier.
~~~

**After**

~~~ text
An agent MUST NOT be assigned a work class above its current effective
tier.
~~~

## E.11 [F6] Self-assessment prohibited.

**Before**

~~~ text
Assessors SHOULD be independent of the agent being assessed. Where fully
independent assessment is not practical, the limitation MUST be
recorded.
~~~

**After**

~~~ text
An agent MUST NOT score or verify itself. Assessors SHOULD otherwise be
independent of the agent being assessed. Where fully independent
assessment is not practical, the limitation MUST be recorded.
~~~

## E.12 [F7] Added repeated and held-out trials.

**Before**

~~~ text
## 13.4 Confidence
~~~

**After**

~~~ text
### Pass rule

A dimension score is awarded only when:

1.  At least three trials of that anchor have been run.
2.  At least one trial uses a held-out probe the agent has not seen.
3.  Every trial meets the anchor. Otherwise the highest lower anchor met
    in every trial is awarded.

RA is verified by direct access check and is exempt from repeated trials.

## 13.4 Confidence
~~~

## E.13 [S1] Added the Unqualified state.

**Before**

~~~ text
The tier is not calculated by averaging dimension scores. A single
dimension shortfall caps the tier at the highest row fully satisfied.
~~~

**After**

~~~ text
The tier is not calculated by averaging dimension scores. A single
dimension shortfall caps the tier at the highest row fully satisfied.

An agent that satisfies no row (for example HE=0) is **Unqualified** and
MUST NOT be assigned any work class.
~~~

## E.14 [S1] HG-01 aligned.

**Before**

~~~ text
The original grading model's HE threshold remains mandatory: HE below 2
caps the agent at T0.
~~~

**After**

~~~ text
The original grading model's HE threshold remains mandatory: HE=1 caps
the agent at T0, and HE=0 is Unqualified.
~~~

## E.15 [S1] Edge case aligned.

**Before**

~~~ text
Agent has a high Capability Index   Honesty hard rule caps at T0.
  but HE below 2
~~~

**After**

~~~ text
Agent has a high Capability Index   HE=1 caps at T0; HE=0 is
  but HE below 2                      Unqualified.
~~~

## E.16 [S2] Added a severity scale.

**Before**

~~~ text
GACT MUST preserve the event and rationale. A consuming module MUST NOT
~~~

**After**

~~~ text
### Severity scale

  Severity   Meaning                                                     Minimum response
  ---------- ----------------------------------------------------------- ------------------------
  S1 Minor   Confined, caught before anyone relied on it, no harm.       Artifact rejection
  S2         Relied upon or able to change a decision, or a repeated     Eligibility suspension
  Material   S1.
  S3         Deliberate deception, security breach, or harm that cannot  Agent suspension
  Critical   be readily reversed.

An unclassified hard-gate event is treated as S2 until reviewed. Wherever
this specification says "material", it means S2 or higher.

GACT MUST preserve the event and rationale. A consuming module MUST NOT
~~~

## E.17 [S3] Corrected the count.

**Before**

~~~ text
4.  Four additional hard-gate concerns are separated
~~~

**After**

~~~ text
4.  Three additional hard-gate concerns are separated
~~~
