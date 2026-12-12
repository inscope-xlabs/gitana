# Phase S formal acceptance record (S1 to S6)

Dec 11, 2026 · @Douglas John

## Purpose and scope

This record holds the formal acceptance outcome for each Phase S task (S1 to S6) of the Gitana Tool Bridge merged plan. Recording an outcome for every task closes IR-007 and clears the Phase S dependency for G1 and G2.

The owner accepted the design of S1 to S6 on 4 December 2026. That acceptance does not waive coding standards, security requirements or acceptance testing. Passing unit tests are evidence toward acceptance, not acceptance itself, and plan prose is never evidence.

| Field | Value |
| --- | --- |
| Baseline commit on `main` |  |
| CI run (build and unit tests) |  |
| Acceptance performed by |  |
| Record kept by |  |
| Acceptance period |  |

## Acceptance rules and result key

A task is accepted only when each of its criteria has objective, repeatable evidence and a recorded result. The rules below come from the plan and the owner's 4 December 2026 directive.

1. Run each security criterion on both the local (Path A) and relay (Path B) channels. The two must enforce equivalent authorization.
2. Revocation must stop every later operation. A request already dispatched is reconciled, never recalled.
3. S5 is not security-complete without the S2 approval-integrity guarantees, so S2 evidence is checked together with S5.
4. Existing acceptance gates are not bypassed. Standard 2 passes follow the owner's order: S5, S2, S4, S6, S1, S3.
5. Evidence is a named test, a CI run, a commit or a device log. State where a reviewer can repeat it.

| Result | Meaning |
| --- | --- |
| PASS | Criterion met; evidence recorded and repeatable |
| FAIL | Criterion not met; raise an IR entry |
| PASS WITH DEVIATION | Met only with a recorded deviation the owner has accepted |
| BLOCKED | Cannot be checked yet; name the blocker |
| NOT RUN | No check performed yet |

## Summary of results

No task has a recorded acceptance outcome yet. Fill the Result and Date columns as each section below is completed; the status column shows where the plan stood on 11 December 2026.

| Task | Standard 2 order | Plan status | Result | Date |
| --- | --- | --- | --- | --- |
| S1 Task intake | 5 | Standard 1 complete; Standard 2 tests owed | NOT RUN |  |
| S2 Session Plan and approval | 2 | Standard 2 complete once CI is green | NOT RUN |  |
| S3 Repository bootstrap | 6 | Standard 1 complete; Standard 2 tests owed | NOT RUN |  |
| S4 Session and execution grant | 3 | Standard 1 complete; Standard 2 tests owed | NOT RUN |  |
| S5 Access gate and grant enforcement | 1 | Standard 2 complete once CI is green | NOT RUN |  |
| S6 Session end | 4 | Standard 1 complete; Standard 2 tests owed | NOT RUN |  |

## S1 Task intake

Acceptance holds when an invalid task can never produce a plan. Stage 5 unit tests for S1 are still owed, so no evidence is recorded yet.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Only a `TaskContract` that passes `validate()` can produce a plan |  | NOT RUN |  |
| 2 | An invalid task produces no plan |  | NOT RUN |  |
| 3 | Each result fails closed: Invalid, Stale, RevisionConflict, NotFound, Unavailable |  | NOT RUN |  |
| 4 | A store exception does not leak task content |  | NOT RUN |  |

## S2 Session Plan and approval

Acceptance holds when a changed plan or task revision cannot reuse an earlier approval. Existing automated evidence is listed; it supports acceptance once CI is confirmed green.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Plan is built only from a validated task; operations are a subset of `TaskAuthority.effectiveOperations`; `forbiddenOperations` always wins | `SessionPlanBuilderS2Test` | NOT RUN |  |
| 2 | Unapproved repository, public repository, protected task branch or protected task directory is rejected; protected readable paths are refused | `SessionPlanBuilderS2Test` | NOT RUN |  |
| 3 | A changed plan or task revision cannot use an earlier approval | `SessionPlanApprovalS2Test` | NOT RUN |  |
| 4 | Two different plans never share a digest (unpaired surrogate refused) | `SessionPlanBuilderS2Test` | NOT RUN |  |
| 5 | Cancellation or interference during the repository read changes nothing | `SessionPlanApprovalS2Test`, `GitHubRepositoryInfoReaderS2Test` | NOT RUN |  |
| 6 | The review screen shows every digested field, including revision, steps and limits | `SessionFlowViewModelTest`, `GraphSessionFlowPortTest`, `SessionFlowScreenTest` | NOT RUN |  |
| 7 | Behaviour when an approval is voided during a live session is decided and tested (IR-005) |  | BLOCKED | Owner decision needed |

## S3 Repository bootstrap

Acceptance holds when the task branch and directory exist only after an approved plan, and a failed bootstrap leaves no session and no URL. Stage 5 bootstrap tests are owed, so no evidence is recorded yet.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Bootstrap runs only after the plan is approved |  | NOT RUN |  |
| 2 | Task branch is created from the plan base, and `tasks/<slug>/TASK.md` is committed (task ID, revision, title, objective; no credentials) |  | NOT RUN |  |
| 3 | Branch and directory both read back from GitHub |  | NOT RUN |  |
| 4 | Directory already exists (P2): bootstrap stops, nothing is overwritten, no session, no URL |  | NOT RUN |  |
| 5 | Base branch moved (P3): bootstrap stops and the operator must make a new plan |  | NOT RUN |  |
| 6 | `TASK.md` does not sit under a protected path |  | NOT RUN |  |
| 7 | Bootstrap writes use the shared dispatch, audit and write serialization |  | NOT RUN |  |

## S4 Session and execution grant

Acceptance holds when no agent access exists before the session is created and the credential is issued, on any transport. Stage 5 lifecycle tests are owed, so no evidence is recorded yet.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Session starts `LOCKED` only after bootstrap succeeds; no agent access before that, on either path |  | NOT RUN |  |
| 2 | One credential is issued: a session bearer on Path A, a capability URL on Path B |  | NOT RUN |  |
| 3 | Pairing confirmed on the device moves the session to `ACTIVE` |  | NOT RUN |  |
| 4 | Only one session is open at a time |  | NOT RUN |  |
| 5 | Lifetime 2 hours, extensions up to 2 hours, 8 hour maximum; 20 mutations |  | NOT RUN |  |
| 6 | Expired and unknown credentials are refused |  | NOT RUN |  |
| 7 | A process restart ends the session (Q10) |  | NOT RUN |  |

## S5 Access gate and grant enforcement

Acceptance holds when one test per rule passes on both the local and relay channels. Record each channel's result separately in Notes. S5 is not security-complete without S2.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | The credential resolves to its session; unknown, expired and revoked credentials are refused | `SessionAccessLifecycleS5Test` | NOT RUN |  |
| 2 | Repository, operations and readable paths stay inside the grant | `SessionGrantRulesS5Test` | NOT RUN |  |
| 3 | Writes are allowed only inside the task directory; `TASK.md` is read-only | `SessionGrantRulesS5Test` | NOT RUN |  |
| 4 | Pull request head and base stay inside the grant | `SessionGrantRulesS5Test` | NOT RUN |  |
| 5 | Agent `create_branch` and `delete_file` are denied | `SessionGrantRulesS5Test` | NOT RUN |  |
| 6 | Every mutation needs operator approval; the 20-mutation budget counts declined and expired requests | `SessionGrantRulesS5Test`, `SessionAccessLifecycleS5Test` | NOT RUN |  |
| 7 | Another session reusing a request ID gets `FORBIDDEN` and nothing else | `SessionAccessLifecycleS5Test` | NOT RUN |  |
| 8 | A read in flight is not released if the session is revoked, paused or expired; a change already sent is reported, not recalled | `SessionAccessLifecycleS5Test` | NOT RUN |  |
| 9 | A credential used on the wrong transport is refused | `Name the test (plan does not map it)` | NOT RUN |  |
| 10 | Same cases pass through a real HTTP request on the local routes and through relay request handling (IR-004) |  | BLOCKED | Local route tests use a fake authenticator; relay request frames are not consumed yet |

## S6 Session end

Acceptance holds when completion, expiry, suspension and revocation each take effect immediately and leave dispatched requests for reconciliation. Stage 5 end and revoke tests are owed, so no evidence is recorded yet.

| # | Criterion | Evidence | Result | Notes |
| --- | --- | --- | --- | --- |
| 1 | Completion stops the link and bearer immediately |  | NOT RUN |  |
| 2 | Expiry stops the link and bearer immediately |  | NOT RUN |  |
| 3 | Suspension (pause) stops access immediately; resume behaves as recorded |  | NOT RUN |  |
| 4 | Revocation stops the link and bearer immediately |  | NOT RUN |  |
| 5 | Drafts are dropped and the capability is revoked on session end |  | NOT RUN |  |
| 6 | Undispatched requests are cancelled |  | NOT RUN |  |
| 7 | Revocation during `EXECUTING`: the dispatched request is reconciled, never recalled |  | NOT RUN |  |
| 8 | Credential hash is erased on terminal end; listeners run after the durable state change |  | NOT RUN |  |
| 9 | The task branch and pull request remain after the session ends |  | NOT RUN |  |
| 10 | Timer-driven expiry runs (`expireSessionsDue` on the 15 second supervisor tick) | `BridgeServiceControllerTest` | NOT RUN |  |

## Device checks and deviations

IR-007 leaves open who performs acceptance and which checks must run on a device. Record those decisions here, then list any criterion accepted with a deviation.

| Decision needed | Answer | Decided by | Date |
| --- | --- | --- | --- |
| Who performs and records acceptance |  |  |  |
| Which criteria must be checked on a physical device |  |  |  |

| # | Task and criterion | Deviation | Owner decision | Date |
| --- | --- | --- | --- | --- |
|  |  |  |  |  |

## Sign-off and closure of IR-007

IR-007 closes when an acceptance outcome is recorded for each of S1 to S6. After sign-off, record the outcomes in `merged-plan.md`, then close the IR-007 entry with the date and pull request.

| Role | Name | Decision | Date |
| --- | --- | --- | --- |
| Acceptance performed by |  |  |  |
| Record kept by |  |  |  |
| Project owner |  |  |  |

| Closure step | Reference |
| --- | --- |
| Outcomes recorded in `merged-plan.md` |  |
| IR-007 entry closed (date and pull request) |  |
