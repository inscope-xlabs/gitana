> **GACT v1.0 — Summary** · Part 1 of 7 · Proposed
>
> What GACT is, why it exists and its principles (§1–3).
>
> Section numbers follow the original specification.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

# Gitana Agent Capability & Trust (GACT)

## First-Class Module Specification --- Version 1.0

**Status:** Proposed normative specification\
**Version:** 1.0\
**Date:** 2026-12-14\
**Module class:** First-class Gitana platform module\
**Primary concern:** Agent identity, capability assessment, trust
qualification, performance evidence, and task eligibility\
**Consumers:** Build Branch, Bin Branch, and future Gitana modules

------------------------------------------------------------------------

## Document control

  -----------------------------------------------------------------------
  Field                               Value
  ----------------------------------- -----------------------------------
  Specification                       Gitana Agent Capability & Trust
                                      (GACT)

  Version                             1.0

  Status                              Proposed --- ready for
                                      architectural review

  Scope                               Platform-level agent registration,
                                      assessment, grading, trust gates,
                                      performance, and eligibility

  Ownership                           Independent Gitana module

  Runtime assumptions                 Worker-, model-, provider-, and
                                      platform-agnostic

  Normative language                  **MUST**, **MUST NOT**, **SHOULD**,
                                      **SHOULD NOT**, and **MAY** are
                                      used in their ordinary
                                      standards-document sense
  -----------------------------------------------------------------------

### Design status and interpretation

This specification defines a proposed GACT v1 architecture. It does not
assert that the module, APIs, data stores, or implementation described
here already exist in the Gitana repository. Repository-specific paths,
persistence technologies, transport bindings, and implementation details
are intentionally left to a later implementation design.

The specification combines two complementary views:

1.  **Operational qualification:** the eight-dimension,
    evidence-anchored grading model and five non-averaged tiers from the
    supplied *Grading scheme for agent capability in the Build Branch
    system*.
2.  **Detailed capability profile:** the ten capability categories
    previously accepted for a broader, reusable Gitana agent capability
    profile.

These are not competing score systems. The eight dimensions determine
the operational tier and its hard minimums. The ten-category profile
provides finer-grained capability detail for task matching,
endorsements, and capability-gap analysis. The ten-category profile MUST
NOT be used to average away a failed tier minimum or hard gate.

------------------------------------------------------------------------

# 1. Executive summary

Gitana Agent Capability & Trust (GACT) is a first-class Gitana module
responsible for establishing what an agent is, what it has demonstrated
it can do, how reliably it performs, what operational constraints apply,
and whether it is eligible for a particular task.

GACT is independent of Build Branch. Build Branch is one consumer of
GACT, not its owner. Bin Branch and future Gitana modules can use the
same agent registration, capability passport, qualification, and
eligibility contracts without inheriting Build Branch's domain model.

GACT is designed for environments in which multiple agents, models,
providers, tools, platforms, sessions, and execution contexts may
participate in work. It therefore distinguishes:

-   **Agent identity** from a model name or a session label.
-   **Declared capability** from verified capability.
-   **Intrinsic capability** from the access and tools available in a
    particular execution environment.
-   **Capability grade** from observed performance.
-   **Trust assurance** from capability.
-   **Eligibility** from authorization.
-   **An agent's claim** from independently verified evidence.

GACT uses five operational tiers:

  -----------------------------------------------------------------------
  Tier                    Name                    Operational meaning
  ----------------------- ----------------------- -----------------------
  T0                      Observer                Discussion and
                                                  non-code-grounded
                                                  assistance

  T1                      Reader                  Evidence-backed,
                                                  read-only repository
                                                  analysis

  T2                      Analyst                 Code-grounded analysis
                                                  and design deliverables

  T3                      Implementer             Authorized
                                                  implementation work
                                                  within explicit task
                                                  boundaries

  T4                      Steward                 Dependency-aware
                                                  multi-work-package
                                                  stewardship with human
                                                  checkpoints
  -----------------------------------------------------------------------

A tier is the highest level for which every required dimension minimum
is met and all applicable hard gates are clear. It is not a weighted
average.

GACT also maintains a ten-category capability profile, an independent
performance record, a set of hard and soft gates, and a machine-readable
**Agent Capability Passport**. A consuming module evaluates the passport
against the task's requirements and its own authorization rules.

**GACT does not grant repository, device, operator, credential, or
deployment privileges.** It supplies verified identity and capability
evidence. The consuming module and its security boundary remain
responsible for granting and enforcing permissions.

------------------------------------------------------------------------

# 2. Purpose, goals, and non-goals

## 2.1 Purpose

GACT provides Gitana with a consistent, reusable system for registering,
identifying, evaluating, grading, monitoring, and selecting agents.

It makes agent participation explicit and evidence-based. A Gitana
module should not have to infer an agent's competence from a model
label, marketing description, prior conversation, or self-reported
ability.

GACT translates demonstrated agent capability into a qualification
profile that can be compared with the requirements of a work package or
operation.

## 2.2 Goals

GACT v1 MUST:

1.  Maintain a stable Gitana Agent ID for each registered agent
    identity.
2.  Distinguish agent identity from provider, model, version, session,
    tools, and execution environment.
3.  Record declared and independently verified capabilities separately.
4.  Assess agents through observable, falsifiable probes rather than
    questionnaires alone.
5.  Provide five operational tiers, T0 through T4.
6.  Preserve the eight-dimension qualification model and its
    non-averaged tier minima.
7.  Maintain a detailed ten-category capability profile.
8.  Enforce hard gates and record soft-gate restrictions.
9.  Keep capability, performance, assurance, eligibility, and
    authorization distinct.
10. Publish a versioned, integrity-protected Agent Capability Passport.
11. Allow Gitana modules to evaluate task-specific eligibility using
    stable contracts.
12. Maintain evidence, assessment history, expiry, reassessment,
    suspension, and revocation records.
13. Support multiple providers, models, workers, platforms, and
    execution environments.
14. Make uncertainty and unverified claims visible instead of silently
    treating them as facts.
15. Support human review and explicit approval at the appropriate risk
    boundaries.

## 2.3 Non-goals

GACT v1 does not:

-   Execute agent tasks or manage task workflows.
-   Own Build Branch, Bin Branch, or any other consuming module's
    work-package lifecycle.
-   Replace XGN or define a competing ingress mechanism.
-   Discover, launch, orchestrate, or schedule agents automatically as a
    prerequisite for v1.
-   Grant repository, filesystem, Android, Linux, device, network,
    credential, or deployment permissions.
-   Guarantee the correctness of every future agent output.
-   Treat a provider's model name, a prompt, or an agent's
    self-description as proof of identity or capability.
-   Make a universal claim that one agent is better than another in
    every discipline.
-   Use a single composite score to make every operational decision.
-   Replace code review, task acceptance, tests, human approval, or
    consuming-module policy.

------------------------------------------------------------------------

# 3. Foundational principles

## 3.1 Grade against actual work

Assessment MUST reflect the work Gitana expects the agent to perform.
Generic language-model benchmarks may provide context, but they are not
sufficient evidence for a Gitana tier.

A task's requirements should be expressible in terms of observable work:
repository access, code grounding, tool execution, artifact quality,
governance compliance, honesty, autonomy, scope discipline, and explicit
exit checks.

## 3.2 Evidence before assertion

A capability is verified only to the extent that evidence supports it.
An agent MUST NOT receive credit for an untested claim merely because it
describes the capability convincingly.

Assessment records SHOULD link to probe transcripts, test results,
review records, commits, patches, or other independently inspectable
evidence.

## 3.3 No averaging away critical deficiencies

A high score in writing, reasoning, or speed MUST NOT compensate for a
failure in honesty, grounding, authorization, or another mandatory
qualification.

Tier assignment is threshold-based. Hard gates can block or suspend
qualification independently of numeric scores.

## 3.4 Capability is not permission

A capable agent is not automatically authorized to perform every task it
could technically perform. Authorization remains a decision made by the
relevant Gitana module, security boundary, and human policy where
required.

## 3.5 Identity is not a session

A Gitana Agent ID identifies a registered agent profile. It does not, by
itself, prove that every session claiming that ID is controlled by the
same verified runtime or principal.

Session, runtime, provider, model, toolchain, and environment evidence
MUST be represented separately.

## 3.6 Context matters

An agent can be highly capable but lack repository access, a required
tool, or a suitable execution environment in a particular session. GACT
MUST distinguish what the agent has demonstrated in general from what is
available in the current execution context.

## 3.7 Trust is continuously evidenced

A grade is not a permanent reputation badge. Material changes to the
model, tools, runtime, access, or observed behavior can require
reassessment, restrictions, or suspension.

## 3.8 Modules consume contracts, not internals

GACT publishes stable contracts and passport data. Consuming modules
SHOULD NOT depend on GACT's internal database schema, implementation
language, user interface, or storage engine.

------------------------------------------------------------------------
