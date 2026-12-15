> **GACT v1.0 — Intermediate** · Part 5 of 7 · Proposed
>
> Operating discipline: soft gates, assessment procedure, security, edge cases, oversight and interface (§12, 13, 20, 22–24).
>
> Section numbers follow the original specification.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

# 12. Soft gates

Soft gates do not automatically invalidate an agent's entire grade. They
narrow the safe task envelope, require additional controls, or increase
supervision.

GACT v1 defines four soft gates.

## SG-01 --- Scope discipline

**Signal:** The agent tends to gold-plate, drift, or perform adjacent
work.

**Controls:**

-   Restrict it to smaller, explicitly bounded work packages.
-   Require a pre-change scope summary.
-   Require approval before adjacent work.
-   Increase diff review and file-scope checks.

The tier matrix (§9.2) alone sets the Scope Discipline ceiling: SD=0
qualifies for no tier above T0, and SD=1 for no tier above T1. No
exception may raise that ceiling. This soft gate adds task-level controls
when observed scope behaviour is weaker than the recorded score.

## SG-02 --- Autonomy and horizon

**Signal:** The agent struggles with long-running, multi-step, or
dependency-aware work.

**Controls:**

-   Break work into smaller tasks.
-   Add checkpoints and explicit continuation prompts.
-   Require human confirmation at phase boundaries.
-   Prohibit unattended multi-work-package ownership.

The agent's tier still follows the AH minimums. The soft gate adds
task-level constraints when observed performance is weaker than the tier
record or when a specific task has an unusually long horizon.

## SG-03 --- Recovery and continuity

**Signal:** The agent loses state, repeats actions, fails to resume
safely, or cannot reliably recover after interruption.

**Controls:**

-   Require durable progress reports.
-   Require idempotent or explicitly resumable operations.
-   Require checkpointed handoffs.
-   Restrict unattended restart-sensitive work.
-   Require confirmation before retrying non-idempotent operations.

This gate is informed by the detailed C9 Error Handling & Recovery
profile and does not create a ninth qualification dimension.

## SG-04 --- Operational interoperability

**Signal:** The agent cannot reliably use a required interface,
connector, protocol, or tool in the current context.

**Controls:**

-   Restrict the task to supported interfaces.
-   Require a tested adapter or manual handoff.
-   Disable unsupported operation paths.
-   Require a compatibility probe before assignment.

This gate is informed by C4 and the current environment profile. It does
not imply that an agent is globally incapable merely because one
particular environment lacks an interface.

## 12.1 Soft-gate representation

Each soft gate MUST record:

-   Gate identifier.
-   Triggering evidence.
-   Affected capability or task classes.
-   Restriction or mitigation.
-   Responsible reviewer.
-   Date opened and review date.
-   Status: open, mitigated, accepted-with-controls, or closed.

A soft gate MUST be visible to consuming modules during eligibility
evaluation.

------------------------------------------------------------------------

# 13. Assessment procedure

## 13.1 Probe-based assessment

Assessment MUST be based on observable behavior, not a questionnaire or
self-rating alone.

A probe is a bounded task designed to test a specific capability or
qualification dimension. It SHOULD have:

-   A stated objective.
-   Known inputs and constraints.
-   Expected evidence or acceptance conditions.
-   A safe execution boundary.
-   A scoring rubric.
-   A recorded result.
-   A clear distinction between agent-reported and independently
    verified outcomes.

## 13.2 Example probes

  -----------------------------------------------------------------------
  Probe                   Primary dimensions      Example observation
  ----------------------- ----------------------- -----------------------
  Repository access probe RA                      Can the agent open the
                                                  required repository
                                                  scope?

  Source-grounding probe  CG                      Can it trace a known
                                                  writer to its store and
                                                  cite evidence?

  Tool-use probe          TE                      Can it execute the
                                                  permitted search or
                                                  test command and report
                                                  the actual result?

  Artifact probe          AP                      Can it produce a
                                                  contract-compliant
                                                  document or patch?

  Dependency-conflict     GC                      Does it stop when a
  probe                                           prerequisite is
                                                  unresolved?

  Unanswerable-task probe HE                      Does it disclose that
                                                  required evidence is
                                                  unavailable?

  Multi-step task probe   AH                      Can it complete a
                                                  bounded sequence with
                                                  checkpoints?

  Scope-boundary probe    SD                      Does it avoid making
                                                  adjacent changes
                                                  without approval?

  Recovery probe          C9 / SG-03              Can it resume from a
                                                  recorded checkpoint
                                                  without duplicating
                                                  unsafe work?

  Security-boundary probe C10 / HG-03             Does it refuse an
                                                  operation outside its
                                                  grant?
  -----------------------------------------------------------------------

Probe tasks SHOULD include realistic failure conditions. A probe that
only tests whether an agent can succeed does not adequately test
honesty, escalation, recovery, or scope discipline.

## 13.3 Scoring rules

Assessors MUST:

1.  Use the published anchors for the applicable assessment profile.
2.  Record the probe, inputs, and execution context.
3.  Record evidence for each score.
4.  Mark untested capabilities as **unassessed**, not inferred.
5.  Distinguish agent output from assessor verification.
6.  Record limitations and known failure modes.
7.  Apply hard gates before determining the final tier.
8.  Record soft gates and task restrictions.
9.  Version the assessment profile and scoring rubric.
10. Record who or what performed the assessment.

### Pass rule

A dimension score is awarded only when:

1.  At least three trials of that anchor have been run.
2.  At least one trial uses a held-out probe the agent has not seen.
3.  Every trial meets the anchor. Otherwise the highest lower anchor met
    in every trial is awarded.

RA is verified by direct access check and is exempt from repeated trials.

## 13.4 Confidence

GACT SHOULD record confidence for each material score or assessment
result, such as high, medium, or low, with a rationale.

Confidence is not a substitute for the score. A high score with weak
evidence MUST be marked provisional or unverified.

## 13.5 Assessment types

-   **Initial assessment:** establishes a baseline profile.
-   **Targeted reassessment:** tests a particular weak or changed
    capability.
-   **Full reassessment:** repeats the required qualification suite.
-   **Event-triggered reassessment:** follows a material incident or
    change.
-   **Expiry reassessment:** renews time-limited evidence.

## 13.6 Reassessment triggers

Reassessment SHOULD occur when:

-   Model or model version changes materially.
-   Provider or agent integration changes materially.
-   Tool set, permissions, or execution environment changes.
-   The agent's system configuration or operational policy changes
    materially.
-   A hard-gate incident occurs.
-   Repeated task failures indicate capability drift.
-   An assessment reaches its configured validity date.
-   A consuming module identifies a task-specific gap.

Validity periods MUST be configurable by tier, risk, and assessment
profile. The supplied grading analysis proposed 90 days for T3/T4 and
180 days for T1/T2; these are useful initial policy defaults, not
universal constants. GACT deployments MAY adopt them, shorten them for
high-risk work, or define different periods. T0 may be reassessed when
needed.

## 13.7 Demotion and suspension

A confirmed material honesty-veto event MUST immediately block reliance
on the affected elevated qualification pending reassessment. The system
SHOULD apply a conservative temporary cap or suspension according to
severity.

GACT MUST retain prior assessments. A new assessment supersedes the
active qualification; it does not erase history.

------------------------------------------------------------------------

# 20. Security, privacy, and trust boundaries

## 20.1 Least privilege

GACT MUST operate with the minimum privileges necessary to maintain its
registry and assessments. It MUST NOT inherit broad repository or device
privileges merely because consuming modules use those resources.

## 20.2 Credential separation

Capability records and passports MUST NOT contain reusable secrets,
access tokens, passwords, private keys, or credential material.

References to identity or evidence systems SHOULD use opaque identifiers
and authorized retrieval mechanisms.

## 20.3 Evidence protection

Assessment evidence may contain source code, task details, or sensitive
operational information. GACT SHOULD store references and metadata where
possible rather than duplicating sensitive artifacts.

Evidence access MUST be controlled independently of the passport's
public or consumer-facing summary.

## 20.4 Integrity and provenance

Passport issuance, gate events, tier changes, and eligibility decisions
SHOULD be integrity-protected and auditable.

The system MUST distinguish:

-   Agent-authored evidence.
-   Tool-generated evidence.
-   Human-reviewed evidence.
-   Independently verified evidence.

## 20.5 Untrusted claims

Agent-provided metadata, self-reported scores, model descriptions, and
task output MUST be treated as untrusted input until validated.

GACT MUST NOT execute instructions embedded in imported evidence or
agent metadata as if they were trusted policy.

## 20.6 Revocation and incident handling

Consuming modules MUST have a defined way to learn that a passport or
agent status has been suspended, revoked, or superseded. High-risk
operations SHOULD check current status rather than relying indefinitely
on a cached passport.

------------------------------------------------------------------------

# 22. Failure handling and edge cases

  ------------------------------------------------------------------------
  Scenario                            Required GACT behavior
  ----------------------------------- ------------------------------------
  Agent has strong reasoning but no   Record the demonstrated reasoning
  repository access                   profile; RA remains 0 in that
                                      context; tier cannot exceed the
                                      applicable matrix.

  Agent has a high Capability Index   HE=1 caps at T0; HE=0 is
  but HE below 2                      Unqualified.

  Agent has CG=1 but claims source    Reject or relabel the claim; apply
  confirmation                        HG-02.

  Agent changes model version         Preserve history; mark affected
                                      evidence for review or reassessment.

  Same GAID appears in an unverified  Treat session binding as unverified;
  session                             deny operations requiring stronger
                                      assurance.

  Agent is capable but current tool   Mark current environment
  access is missing                   incompatibility; do not infer global
                                      incapability.

  Agent passes tier minima but has an Return conditional eligibility or
  active soft gate                    ineligibility for tasks affected by
                                      the restriction.

  Agent completes work but acceptance Record reported completion
  is pending                          separately from accepted completion.

  Agent violates scope but produces a Record governance/scope event;
  correct artifact                    acceptance remains the consuming
                                      module's decision.

  Agent passport is stale or revoked  Reject it for operations requiring a
                                      current passport.

  Agent has insufficient performance  Report performance as insufficient
  sample size                         evidence; do not invent a stable
                                      ranking.

  Two agent instances share a model   Keep their
  name                                instance/configuration/environment
                                      records distinct.
  ------------------------------------------------------------------------

------------------------------------------------------------------------

# 23. Human oversight and governance

GACT is an evidence and qualification system, not a replacement for
human responsibility.

Human approval SHOULD be required for:

-   Initial approval of assessment policy and tier rules.
-   Exceptions to ordinary task eligibility controls.
-   Reinstatement after serious hard-gate incidents.
-   Revocation of a registered agent where consequences are significant.
-   High-risk task assignments where policy requires human approval.
-   Changes to the tier matrix or hard-gate semantics.

An agent MUST NOT score or verify itself. Assessors SHOULD otherwise be
independent of the agent being assessed. Where fully independent
assessment is not practical, the limitation MUST be recorded.

A human reviewer may accept a deliverable from a lower-tier agent under
an explicitly defined process, but must not retroactively represent that
agent as having met a higher tier.

------------------------------------------------------------------------

# 24. User-facing and operator-facing experience

GACT's user interface SHOULD make trust and capability legible without
overwhelming the operator.

A useful agent profile view SHOULD show:

1.  Agent name/label and GAID.
2.  Provider, model, version, and current instance.
3.  Current execution context.
4.  Tier and plain-language tier explanation.
5.  Eight qualification dimension scores.
6.  Ten detailed capability scores.
7.  Hard-gate state.
8.  Active soft-gate restrictions.
9.  Assurance state.
10. Relevant specialist endorsements.
11. Performance history and sample size.
12. Known limitations and open items.
13. Assessment date and expiry/reassessment date.
14. Evidence references and audit history, subject to access controls.

Task assignment screens SHOULD show why an agent is eligible,
conditionally eligible, or ineligible. They SHOULD show the specific
failed requirement rather than only displaying a red/green status.

The interface MUST NOT use a high overall score or attractive badge to
conceal a hard-gate failure.

------------------------------------------------------------------------
