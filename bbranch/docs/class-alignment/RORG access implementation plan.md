# RORG access implementation plan

30 Dec 2026 · @Douglas John

Three phases deliver the [design note](https://claude.ai/artifact/LR9KqF8MxH8W6EBJW5Z6mV): foundations with diff and text, then `git_push`, then full Surface Link.

## 1. Basis and rules

1.1. Baseline is `main` at `6100030`. Section numbers, INV and GP identifiers refer to the design note.

1.2. Each file is taken to the required standard in the [Coding Standards](https://github.com/inscope-xlabs/gitana/blob/main/docs/Coding%20Standards.md), working C → B → A. Only executed checks count as evidence.

1.3. Each work item is one reviewable change. New class names below are proposals. Before editing, search the repository for every reference.

1.4. A phase closes when its exit tests pass, the **Build Debug APK** workflow passes on the reviewed commit, the lint report is clean for changed files, and you approve.

| Phase | Delivers | Usable result | Needs decisions |
| --- | --- | --- | --- |
| 1 | Method rules, access profile, handoff index, diff and text | Every class can receive a task and submit by diff or text | OD-1–5, 7–9, 11 |
| 2 | Surface Link slice, provisioning screen, `git_push` session | Class A pushes without touching the real repository | OD-10 |
| 3 | Surface Link operations, Class B links, private-only, Dossier | All four methods | OD-6 |

## 2. Phase 1: foundations, diff and text

| Item | Work | Main files or area | Depends on |
| --- | --- | --- | --- |
| 1.1 | Inventory every creation, handoff and intake path; record decisions | Repository-wide | None |
| 1.2 | Method registry with four identifiers and class table; unbuilt methods show as unavailable | `BuildTaskContract.kt`, `ContractValidator.kt` | 1.1 |
| 1.3 | New contract version, legacy mapping, package export and import | `ContractMigration.kt`, `TaskPackageExporter.kt` | 1.2 |
| 1.4 | Method selection by level; declared class at handoff | `TaskSetupContractBuilder.kt`, setup screens | 1.2 |
| 1.5 | Access profile store, default gateway, read scope | New `TaskAccessProfile`; `BuildBranchGraph.kt` | 1.1 |
| 1.6 | Numbered handoff folder, index tiers, short chat message, prior patches | `ContractProvisioner.kt`, `AgentHandoffPromptBuilder.kt`, `AgentPromptBuilder.kt` | 1.4, 1.5 |
| 1.7 | Class-based handoff, paste file selection and numbered parts, direct access | `RorgTaskAccess.kt`, `AgentAccessDeliveryService.kt` | 1.6 |
| 1.8 | Diff and text adapters producing one candidate-delivery record | `delivery/`, `delivery/patch/` | 1.3 |
| 1.9 | Persist method, class, evidence and outcome; revoke on task state change | Room entities, task ledger, reconciliation | 1.8 |

**Exit tests**

- Full class × method matrix is enforced at publication, handoff and intake.
- Contracts 1.1–1.3 keep their digests and gain no method.
- INV-01–18, 20 and 21 pass, except Class B link cases.
- Stale baseline, out-of-scope path and malformed envelope change nothing.
- A restart during apply ends in a known, recoverable state.

## 3. Phase 2: git\_push session

**Gate before building (2.1).** On each target Class A agent, confirm it can open the composed link, reach the gateway, run `openssl` and push to `github.com`. Also confirm that your GitHub token can create and delete private repositories, that a one-repository PAT behaves as expected, and that revocation works on a disposable token.

| Item | Work | Main files or area | Depends on |
| --- | --- | --- | --- |
| 2.2 | Surface Link slice: pairing, request command, status reply | `bridge/`, `relay/`; per the v3 specification | 2.1 |
| 2.3 | Gateway: one-time delivery, revocation copy and timer; installed from the app | New Worker, separate from RORG and the relay | 2.1 |
| 2.4 | Session state machine and durable store | New `GitPushSession` | Phase 1 |
| 2.5 | Provisioning screen with stages, elapsed time and resume | `provision/`, `ui/` | 2.4 |
| 2.6 | Repository create, PAT paste and checks, seeding | `ContractProvisioner.kt`, `github/` | 2.4, 2.5 |
| 2.7 | Approval screen, fingerprint match, RSA-OAEP delivery, agent script | New; `bbranch-task-agents.md` | 2.2, 2.3, 2.6 |
| 2.8 | Commit pinning, path checks, approval, transfer | `GitDataCommitter.kt`, `EffectiveDiffChecker.kt` | 2.6 |
| 2.9 | Revoke, delete, deadline, recovery; retire direct push to the real branch | Reconciliation, handoff builders | 2.7, 2.8 |

**Session states:** `PROVISIONING` → `AWAITING_PAT` → `READY` → `DELIVERED` → `SUBMITTED` → `APPROVED` → `CLOSED`. Any state can end in `REVOKED` or `CANCELLED`. Failed cleanup stays visible as `CLEANUP_PENDING` and is retried.

**Exit tests**

- GP-01–07 pass, with INV-06, 07 and 19.
- A second claim of the token fails; an unapproved request receives nothing.
- With the phone off, the PAT is revoked at the deadline.
- App closed at each provisioning stage resumes or rolls back cleanly.
- No PAT appears in chat, repository, logs or audit records.
- One real end-to-end task is completed on a device.

## 4. Phase 3: Surface Link, release

| Item | Work | Depends on |
| --- | --- | --- |
| 3.1 | Test link preview, prefetch, retry and size limits on each target app | Phase 2 |
| 3.2 | `read`, `edit`, `submit`; staged changes, grants and approval bound to the exact change digest | 3.1 |
| 3.3 | Command journal, idempotency and recovery after restart | 3.2 |
| 3.4 | Surface Link adapter into the candidate-delivery record; enable Level 2 | 3.2, 3.3 |
| 3.5 | Class B RORG links in the handoff index; redeploy gateway | OD-6 |
| 3.6 | Private-only restriction and in-app transfer for every method; plan existing public tasks | 3.4 |
| 3.7 | Dossier adapters for methods its profile allows; restrictions unchanged | 3.4 |
| 3.8 | Operator history: class, method, writer, evidence; documentation and status records | All |

**Exit tests**

- Class C is refused `surface_link_v3`; classes A and B succeed.
- A changed change set or base branch invalidates approval.
- A prefetched or repeated link causes no duplicate effect. Apps that fail this are read-only or excluded.
- Public repositories are refused by every delivery method.
- All four methods are demonstrated on real tasks.

## 5. Risks and close-out

| Risk | Effect | Response |
| --- | --- | --- |
| Agent sandbox cannot reach the gateway | `git_push` delivery fails | Gate 2.1; use diff or text |
| App cannot open composed links | Surface Link unusable there | Gate 3.1; exclude the app |
| Manual PAT step is abandoned | Provisioning stalls | Resume or cancel with full rollback |
| Cleanup fails or phone stays off | Repository remains after revocation | `CLEANUP_PENDING`, retried at next run |
| Agent copies its PAT | Misuse until revoked | One disposable repository, deadline, revocation |
| Existing users have public repositories | Private-only change blocks tasks | Warn early; let open tasks finish |

**Records to update:** contract schemas, class and route definitions, RORG addendum register for OD-2, a new addendum for session PAT delivery, runbooks and the status report.

**To start:** accept or change the decisions for Phase 1, then authorise item 1.1. This plan gives no dates because team capacity and agent availability are not set.
