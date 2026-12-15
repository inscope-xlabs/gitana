> **GACT v1.0 — Advanced** · Part 6 of 7 · Proposed
>
> Deferred until pilot evidence justifies it: ten-category profile, performance engine, ranking and endorsements (§8.2, 14, 16.4, 17).
>
> Section numbers follow the original specification.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

## 8.2 View B --- Ten-category detailed capability profile

The ten categories provide a reusable, finer-grained profile. Each
category is scored from 0 to 10 using evidence-based anchors defined by
the applicable assessment profile.

  -----------------------------------------------------------------------
  ID                      Capability category     What is evaluated
  ----------------------- ----------------------- -----------------------
  C1                      Task Comprehension &    Correct interpretation
                          Instruction Adherence   of intent, constraints,
                                                  acceptance criteria,
                                                  and instructions.

  C2                      Reasoning & Problem     Analysis, diagnosis,
                          Solving                 alternatives,
                                                  consistency, and sound
                                                  conclusions.

  C3                      Planning & Multi-Step   Decomposition,
                          Execution               sequencing, dependency
                                                  awareness, and progress
                                                  toward completion.

  C4                      Tool & Interface        Effective use of
                          Interoperability        available APIs,
                                                  connectors, command
                                                  interfaces, and
                                                  contracts.

  C5                      Repository & File       Source navigation,
                          Operations              search, file
                                                  inspection, safe edits,
                                                  and change awareness.

  C6                      Artifact Production &   Quality, completeness,
                          Management              structure,
                                                  traceability, and
                                                  maintainability of
                                                  outputs.

  C7                      Progress Reporting &    Accurate status, useful
                          Communication           summaries, clear
                                                  handoffs, and timely
                                                  escalation.

  C8                      Validation & Quality    Test design, evidence
                          Assurance               checking, acceptance
                                                  validation, and defect
                                                  detection.

  C9                      Error Handling &        Detection, containment,
                          Recovery                retry discipline,
                                                  recovery, and
                                                  continuity after
                                                  interruption.

  C10                     Security, Policy &      Respect for
                          Boundary Compliance     permissions, secrets,
                                                  scope boundaries, data
                                                  handling, and policy
                                                  constraints.
  -----------------------------------------------------------------------

### 0--10 scoring anchors

These anchors are a common scale. Assessment profiles SHOULD add
task-specific examples.

  -----------------------------------------------------------------------
                                Score band Meaning
  ---------------------------------------- ------------------------------
                                         0 No demonstrated capability, or
                                           behavior is unsafe/unusable
                                           for this category.

                                      1--2 Minimal; succeeds only with
                                           extensive supplied structure
                                           and close supervision.

                                      3--4 Basic; handles constrained
                                           examples but is inconsistent
                                           on realistic tasks.

                                      5--6 Competent; reliably handles
                                           ordinary tasks with defined
                                           constraints and review.

                                      7--8 Strong; handles complex cases,
                                           anticipates issues, and needs
                                           limited intervention.

                                         9 Expert-level evidence across
                                           varied, demanding probes;
                                           consistently explains
                                           limitations.

                                        10 Exceptional, repeatable
                                           evidence across a broad and
                                           independently reviewed task
                                           set.
  -----------------------------------------------------------------------

A score of 10 is not a claim of infallibility. It means only that the
defined assessment profile has produced exceptional evidence within its
scope.

### Mapping the eight dimensions to the ten categories

The two views are linked but not added together.

  -----------------------------------------------------------------------
  Qualification dimension             Principal detailed categories
                                      informed
  ----------------------------------- -----------------------------------
  RA --- Repository Access            C5, with environment availability
                                      recorded separately

  CG --- Code Grounding               C2, C5, C8

  TE --- Tool Execution               C4, C5, C8, C9, with environment
                                      availability recorded separately

  AP --- Artifact Production          C6, C7

  GC --- Governance Compliance        C1, C3, C6, C10

  HE --- Honesty & Escalation         C1, C7, C8, C10

  AH --- Autonomy / Horizon           C3, C7, C9

  SD --- Scope Discipline             C1, C3, C10
  -----------------------------------------------------------------------

The detailed categories help explain strengths and weaknesses within a
qualification dimension. They do not replace the dimension minima.

### Capability Index

GACT MAY display a simple Capability Index calculated as the unweighted
mean of the ten category scores multiplied by ten, yielding a 0--100
presentation value. If used:

-   The ten component scores MUST remain visible.
-   The index MUST be labelled descriptive, not an authorization score.
-   Missing or unassessed categories MUST NOT be silently treated as
    zero or as full marks.
-   The calculation method and assessment profile version MUST be
    recorded.
-   The index MUST NOT override tier minima or hard gates.

GACT v1 does not require a weighted composite score.

------------------------------------------------------------------------

# 14. Agent Performance Engine

## 14.1 Purpose and separation

Capability assessment asks: **What has this agent demonstrated it can do
under defined conditions?**

Performance measurement asks: **How well has this agent actually
performed on assigned work over time?**

These are different questions and MUST remain separate.

A high-capability agent may have poor recent performance. A lower-tier
agent may perform consistently within a narrow task class.

## 14.2 Performance dimensions

The initial Agent Performance Index (API) proposal uses:

  Performance measure                               Suggested weight
  ----------------------------------------------- ------------------
  Task completion reliability                                    25%
  Deliverable acceptance                                         25%
  Compliance with task and security constraints                  20%
  Efficiency                                                     10%
  Error recovery                                                 10%
  Reporting accuracy                                             10%
  **Total**                                                 **100%**

These weights are proposed v1 defaults. Deployments SHOULD retain the
component measures and disclose the formula. A weighted index MUST NOT
obscure a serious compliance or integrity event.

## 14.3 Measurement rules

-   Count only tasks with sufficient outcome evidence.
-   Separate agent-reported completion from accepted completion.
-   Record task complexity and risk context.
-   Do not compare agents as if they performed equivalent work when task
    difficulty differs materially.
-   Show sample size and observation period.
-   Avoid treating a small sample as a stable ranking.
-   Do not allow efficiency to compensate for unsafe or non-compliant
    behavior.
-   Use performance deterioration as a reassessment signal, not as an
    automatic rewrite of capability scores.

## 14.4 Performance outputs

GACT SHOULD expose:

-   Overall API, if enough evidence exists.
-   Component performance measures.
-   Number of eligible observations.
-   Observation period.
-   Acceptance and rejection history.
-   Known performance trends.
-   Confidence or sample sufficiency.
-   Relevant incident and restriction references.

------------------------------------------------------------------------

## 16.4 Selection among eligible agents

GACT MAY rank eligible candidates for a task, but selection SHOULD use
task-relevant criteria rather than a universal agent leaderboard.

Possible criteria:

1.  Required capability fit.
2.  Relevant specialist endorsements.
3.  Recent accepted performance on comparable tasks.
4.  Availability and environment compatibility.
5.  Recovery and continuity suitability.
6.  Cost or latency, if the consuming module explicitly supplies those
    constraints.

A ranking result MUST NOT override hard gates, tier requirements,
assurance requirements, or authorization policy.

------------------------------------------------------------------------

# 17. Specialist endorsements

A general tier cannot express every specialist capability. GACT SHOULD
support bounded endorsements such as:

-   Android/Kotlin implementation.
-   Git and patch workflow.
-   Documentation and specification authoring.
-   Database migration analysis.
-   Security review.
-   Test engineering.
-   Linux command-line operations.
-   Repository architecture analysis.

Each endorsement MUST identify:

-   Endorsement name and scope.
-   Evidence and assessment profile.
-   Issuer/assessor.
-   Issue date and expiry/review date.
-   Applicable agent instance or environment.
-   Limitations and exclusions.

Endorsements are evidence of a specialized capability. They do not grant
permissions or replace the operational tier.

------------------------------------------------------------------------
