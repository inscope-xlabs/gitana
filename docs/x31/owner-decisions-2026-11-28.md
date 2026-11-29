# Gitana Tool Bridge: Owner Decisions and Plan Clearance

| Field | Value |
|---|---|
| Repository | `inscope-xlabs/gitana` |
| Plan | `docs/x31/merged-plan.md` |
| Baseline commit | `3b413f1` (merge of PR #17) |
| Prepared | 28 November 2026 |
| Status | Awaiting owner answers |

## How to answer

1. Write an option letter after each **Answer:**. Option **A is always the default**.
2. To choose something else, write `OTHER:` followed by your wording. Add conditions under **Notes** if needed.
3. A blank answer stays **open**, unless you set bulk acceptance in Part 0 to `YES`.
4. Authorisations (Part 10) are never covered by bulk acceptance. A blank authorisation means **not authorised**.
5. Each answer authorises what its **Authorises** line says, subject to the limits you set in Part 10.
6. **Do not put tokens, keys, passwords or other secrets in this file.**

Tags: **[BLOCKING]** stops named plan tasks. **[BEFORE RUN]** is needed before the live or release stage only.
**[CONFIRM]** records or checks something already settled or proposed. "New proposal" marks a default that comes
from this questionnaire and is not yet in any specification or in the plan.

---

## Part 0: Bulk acceptance and settled items

**Accept the default (A) for every question I leave blank in Parts 1 to 9?** (`YES` / `NO`, blank means `NO`)

**Answer:**

### Q00 [CONFIRM] Stale entries in the plan's "Open decisions" list
Items 1 to 4 of that list are already decided: response model (`RTB-D10`), cancel route and lifecycle edges
(`RTB-D11`), pull request rules (`RTB-D12`) and repository canonicalization (`RTB-D13`).

- **A.** Keep those decisions and remove items 1 to 4 from the open list. *(default)*
- **B.** Reopen one or more of them (name them under Notes).

**Answer:** A
**Notes:**
**Authorises:** editing the open-decisions section of the plan. B authorises no change until the new decision is recorded.

---

## Part 1: Session Plan, scope and bootstrap (A9)

### Q01 [BLOCKING: A9, S2, S5] What may the agent write?
This is the most consequential choice. The plan makes `tasks/<task-id>/` the session's only path scope, so an agent
**cannot edit source code** anywhere else in the repository.

- **A.** Task directory only. Enough for the sample task. Wider scope becomes a later change. *(default)*
- **B.** Task directory plus extra writable paths listed in the Session Plan and shown to you for approval. Protected
  paths stay denied. (New proposal.)
- **C.** Anywhere on the task branch except protected paths and `TASK.md`. (New proposal.)

**Answer:** A
**Notes (for B, give example paths):**
**Authorises:** recording the write scope in the v2 specification and plan, and building S2 and S5 to it.

### Q02 [BLOCKING: A9, S5, E7] What may the agent read?
The plan limits reads to the task directory on the task branch.

- **A.** Same as the plan: task directory only. *(default)*
- **B.** Any non-protected path on the task branch is readable; writes still follow Q01. (New proposal.)
- **C.** Only read paths listed in the Session Plan. (New proposal.)

No option allows reading other branches. See Q13.

**Answer:** C
**Notes:** If you chose B or C for Q01, consider B or C here, since an agent usually needs to read what it edits.
**Authorises:** recording the read scope, and building S5 and the read links in E7 to it.

### Q03 [BLOCKING: A9, S2] Task branch, task directory and naming rule (includes Navigation N3)
- **A.** Branch `agent/<slug>` and directory `tasks/<slug>/`, exact names only. Slug rule (new proposal): lowercase the
  task ID; replace each run of characters outside `a-z0-9` with `-`; trim leading and trailing `-`; reject if empty,
  longer than 64 characters, or colliding with another task's branch or directory. *(default)*
- **B.** Same, but you may edit the branch and directory names on the plan review screen before approval.
- **C.** Grant a reserved prefix (`agent/<slug>*`) instead of one exact branch.

**Answer:** A
**Notes:**
**Authorises:** recording the names and slug rule, and building S2 and S3 to them.

### Q04 [BLOCKING: A9, S3] Does `TASK.md` stay in the pull request?
- **A.** Yes. It stays as a record of the task. No credentials are ever written to it. *(default)*
- **B.** No. Gitana removes it before the pull request. This needs a third Gitana write beyond the two that plan
  approval authorizes, and a rule for when it runs.

**Answer:** A
**Notes:**
**Authorises:** recording the rule and building S3 to it.

### Q05 [BLOCKING: A9, S1, S2] Session Plan record and approval
- **A.** As in the plan: a record separate from `TaskContract`, referring to task ID and revision, with repository, base
  branch, task branch, task directory, operations, ordered steps, limits, lifetime and channel. Approval is bound to a
  SHA-256 digest of a canonical serialization (digest form is a new proposal). Any plan or task revision change voids
  it. Approval covers exactly the two bootstrap writes. Public repositories are refused. *(default)*
- **B.** As A with changes (list them).

**Answer:** A
**Notes:**
**Authorises:** recording A9 in the v2 specification and building S1 to S3.

### Q06 [BLOCKING: A9, A10] Where does the new session code live?
The plan requires locations to be recorded before any file is created.

- **A.** A new pure Kotlin module `bridge/session` for intake, plan, bootstrap, grant, access policy and session end.
  Screens stay in `app`; ports stay in `bridge/core`. (New proposal.) *(default)*
- **B.** A `session` package inside `bridge/core`.

**Answer:** B
**Notes:**
**Authorises:** creating the chosen module or package, including the Gradle settings entry.

---

## Part 2: Session and grant (A10)

### Q07 [BLOCKING: A10, D2 rework] Path A credential
- **A.** A per-session bearer, issued after bootstrap, replaces the long-lived local-client bearer. Amends `RTB-22`,
  `RTB-23`, the pairing flow in `RTB-D02` and plan task D2. *(default)*
- **B.** Keep the long-lived bearer for client identity and also require a session credential.
- **C.** Keep only the long-lived bearer; resolve the session on the phone. Only workable with one active session.

**Answer:** A
**Notes:**
**Authorises:** amending the v2 specification and the "Navigation Transport boundary" note, and reworking D1 to D3.

### Q08 [BLOCKING: A10, S4, S6] Session lifetime (Navigation N1, session part)
- **A.** 2 hours. Each extension is an explicit action on the device, adds up to 2 hours, with a hard maximum of 8 hours
  from creation. (The extension step and maximum are new proposals.) *(default)*
- **B.** Fixed 2 hours, no extension.
- **C.** Other values (state initial, step and maximum).

**Answer:** A
**Notes:**
**Authorises:** recording the lifetime and building S4 and S6 to it.

### Q09 [BLOCKING: A10, S4] Limits per session
- **A.** One active session on the phone at a time; at most 20 agent mutation requests per session; the plan's draft and
  command limits also apply. (New proposal.) *(default)*
- **B.** Different numbers (state them).

**Answer:** A
**Notes:**
**Authorises:** recording the limits and enforcing them in S4 and S5.

### Q10 [BLOCKING: A10, S6] Session state and restart
- **A.** Session, draft and capability state stays in memory. A phone or service restart ends the session. The branch
  and pull request remain. *(default)*
- **B.** Persist sessions across restart. This needs an `RTB-07` amendment and more storage work.

**Answer:** A
**Notes:**
**Authorises:** recording the rule and building S4 and S6 to it.

### Q11 [BLOCKING: A10, S4] Session states
- **A.** Adopt Navigation Transport section 5 states, with pairing replacing the chat PIN and `WAITING_FOR_TURN` left
  unused because turn gates are deferred. *(default)*
- **B.** Include turn gates now. This adds scope to S and E.

**Answer:** A
**Notes:**
**Authorises:** recording the states and building the session state machine.

### Q12 [BLOCKING: S5] Approval per mutation (Navigation N4) and scope changes (N8)
- **A.** Every agent mutation needs your approval on the device. Scope cannot widen mid-session; start a new session. *(default)*
- **B.** Allow some writes without approval, or allow widening mid-session (state which).

**Answer:** A
**Notes:**
**Authorises:** recording the rules and building S5 to them.

### Q13 [BLOCKING: S5] Reads of other refs (Navigation N7)
- **A.** None. `list_branches` returns only the task branch. *(default)*
- **B.** Also allow read-only access to the plan's base branch, within the Q02 path scope.

**Answer:** A
**Notes:**
**Authorises:** recording the rule and building S5 to it.

---

## Part 3: Approval timing and request handling

### Q14 [BLOCKING: A11, B6, E4] How long do you have to approve? (plan open item 8)
The relay expiry is 300 seconds (`RTB-D17`) and includes your approval time.

- **A.** 300 seconds on both paths. If it lapses the request expires and the agent submits again. *(default)*
- **B.** Raise the maximum to 600 seconds. Amends `RTB-D17`, `DV-RTB-RELAY-EXPIRY-S` and the relay documents.
- **C.** 300 seconds on the relay and a different local value (state it).

**Answer:** C
**Notes:**
**Authorises:** recording the window and building B6 and E4 to it.

### Q15 [BLOCKING: B1, B6, B10] End-to-end deadline conflict
`DV-RTB-TIMEOUT-E2E-S` allows 120 seconds from accepted to terminal, which is shorter than the approval window.

- **A.** The 120 seconds covers processing only and excludes time in `AWAITING_APPROVAL`. The request's `expires_at`
  caps the total before dispatch. (New proposal.) *(default)*
- **B.** Keep 120 seconds including approval; approval must happen within it.
- **C.** Raise the deadline to match the Q14 window plus execution time.

**Answer:** C
**Notes:**
**Authorises:** amending Appendix D and building B1, B6 and B10 to it.

### Q16 [BLOCKING: D3, G1] When is `202` returned?
This applies to the four mutating operations. Code reading shows the tool route sends `202` only after processing completes, inside a 60 second timeout. A request
waiting for approval can therefore time out before the agent gets an ID. This has not been reproduced by a test.

- **A.** Return `202` as soon as the request is accepted and continue processing in the service's own scope. *(default)*
- **B.** Keep the current behaviour and require approval within 60 seconds.

**Answer:** A
**Notes:**
**Authorises:** changing `BridgeService`, `ToolRoute` and their tests.

---

## Part 4: Navigation surface over the relay (A11)

### Q17 [BLOCKING: A11, E5 to E8] Adopt the Phase E rules (includes Navigation N1 links, N2, N5)
- **A.** As written in the plan: six-digit challenge shown only on the device (replaces the chat PIN); capability `cap_`
  plus 22 base64url characters; single-use links with a 10 minute lifetime; 90 second identical-retry reply cached on
  the phone; commands `new`, `set`, `append`, `replace`, `unset`, `preview`, `show`, `commit`, `cancel`, `status`;
  64 KB draft, 2 KB per command, 900 character URL, 512 commands per session. *(default)*
- **B.** As A with changes (list them).

**Answer:** A
**Notes:**
**Authorises:** updating the Navigation Transport and relay specifications and building E5 to E8.

### Q18 [BLOCKING: A11, E7, G2] Agent-written content (Tier C, Navigation N6)
- **A.** Off by default; you opt in per session on the plan review screen. The sample task session opts in, since it
  writes a file. Only chat apps that pass the E9 probe may be used with it. *(default)*
- **B.** On by default.
- **C.** Not available. Path B then cannot complete the `write_file` step of the sample task.

**Answer:** A
**Notes:**
**Authorises:** recording the rule and building E6 and E7 to it.

### Q19 [BLOCKING: A10, A11, E1] Credential in the navigation URL
v2 section 5.1 forbids credentials in URLs. The session link carries one.

- **A.** Add a `TASK_SESSION` credential class as a narrow exception for the navigation route only: short-lived,
  single-use, revocable, never logged, and never derived from any other credential. *(default)*
- **B.** No exception. Path B as planned cannot be built.

**Answer:** A
**Notes:**
**Authorises:** amending the Credential Contract and v2 section 5.1, and building E1, E2 and E8.

### Q20 [BLOCKING: A11, E1, E4] Added error codes
- **A.** Add `SESSION_LOCKED`, `SESSION_SUSPENDED`, `LINK_CONSUMED`, `LINK_EXPIRED`, `SEQ_INVALID`, `SCOPE_VIOLATION`,
  `REPO_NOT_PRIVATE`, `DRAFT_LIMIT`, `DRAFT_HASH_MISMATCH` and `DEVICE_OFFLINE`. Omit `TURN_NOT_CLEARED` while turn
  gates are deferred (add it if you choose Q11 B). *(default)*
- **B.** As A with changes (list them).

**Answer:** A
**Notes:**
**Authorises:** updating `error.v1.json`, `ErrorCode.kt`, the error table and `SCHEMAS.md`.

### Q21 [BLOCKING: A11, E1] Relay agent POST routes (plan open item 9; relay D2)
- **A.** Defer them; the sample task does not need them. Agent bearer or JWT authentication is decided if they are
  enabled later. Any enabled route must pass the session access gate. *(default)*
- **B.** Build them now, with a per-agent long random bearer stored only as a verifier.

**Answer:** A
**Notes:**
**Authorises:** recording the deferral, or for B adding the routes and authentication to E1.

### Q22 [BLOCKING: E3] Device WebSocket authentication (relay D3, D5)
- **A.** Device credential in the `Authorization` header on the upgrade request, checked before upgrading; never in a
  query string. Device ID is an opaque `dev_<opaque>` value with a metadata-only registry. *(default)*
- **B.** Authenticated first message after upgrade.

**Answer:** A
**Notes:**
**Authorises:** updating the relay specification and building E1 and E3.

### Q23 [BLOCKING: E1, E3] Offline handling, retention and heartbeat (relay D7, D8, D9)
- **A.** No queue: return `DEVICE_OFFLINE`. The relay retains no results or content; only the phone's 90 second retry
  cache applies, replacing the relay D8 default of 60 seconds. Ping every 30 seconds, timeout at 90 seconds. *(default)*
- **B.** Different values (state them).

**Answer:** A
**Notes:**
**Authorises:** updating the relay specification and building E1 and E3.

### Q24 [BLOCKING: E3, E4] Per-message MAC (relay D10)
The plan has no task for this yet. It is not end-to-end protection: the relay stays trusted.

- **A.** Adopt it, add it to E3 and E4, and review it before production. *(default)*
- **B.** Rely on TLS and device authentication for the proof of concept; require the MAC before production.

**Answer:** A
**Notes:**
**Authorises:** recording the choice, and for A adding the MAC to the relay contract, plan and E3 and E4.

### Q25 [BLOCKING: E1] Logging of repository paths (relay D11)
- **A.** Treat paths as sensitive: no paths, query strings, content or capabilities in relay or edge logs. *(default)*
- **B.** Allow paths in restricted logs.

**Answer:** A
**Notes:**
**Authorises:** recording the logging rule and testing it in E9.

---

## Part 5: Relay service (A12, plan open item 10)

### Q26 [BLOCKING: A12, E1, E2, G2] Location, language and build
- **A.** `relay/worker/` in this repository; TypeScript; Wrangler; tests run locally on the Workers runtime (Vitest with
  the Cloudflare test tooling); a CI job runs those tests. (New proposal.) *(default)*
- **B.** A separate repository (name it).
- **C.** Other directory or stack (state it).

**Answer:** A
**Notes:**
**Authorises:** creating the relay project, its dependencies and its test-only CI job. It does not authorize deployment.

### Q27 [BEFORE RUN: G5] Account and deployment (relay D1)
- **A.** A dedicated Cloudflare account or project with MFA and least-privilege tokens. You deploy by hand; no
  deployment from CI. Use the default `workers.dev` hostname for the proof of concept. *(default)*
- **B.** CI deployment using a secret you store in GitHub.
- **C.** Custom domain (name it).

**Answer:** B
**Notes (account owner and hostname; no tokens):** will provide these before G5 run.
**Authorises:** recording the deployment method and writing deployment instructions.

---

## Part 6: Dependencies and platform

### Q28 [BLOCKING: D1] Local HTTP server (plan open item 5, first part)
- **A.** Approve Ktor 3.6.1 with the CIO engine, already in use. *(default)*
- **B.** Another engine or version (state it).

**Answer:** A
**Notes:**
**Authorises:** keeping that dependency and recording the approval in the plan.

### Q29 [BLOCKING: E3] Relay WebSocket client (plan open item 5, second part)
- **A.** OkHttp WebSocket, latest stable release at implementation time, exact version pinned in the version catalog. *(default)*
- **B.** Ktor client WebSockets with the same Ktor version.

**Answer:** A
**Notes:**
**Authorises:** adding that dependency to `bridge/relay`.

### Q30 [BLOCKING: F2, F3, F4] Storage libraries
- **A.** Room for audit and request metadata and DataStore for policy configuration, latest stable at implementation
  time, pinned. Secrets use Android Keystore-backed encryption. *(default)*
- **B.** Other libraries (state them).

**Answer:** A
**Notes:**
**Authorises:** adding those dependencies and any build plugin they require.

### Q31 [BLOCKING: D1, RTB-T03] Connection limit (`RTB-20`)
The CIO engine has no maximum connection count, and Appendix D gives no value.

- **A.** Cap concurrent HTTP requests in the application at 8, add the value to Appendix D, and record that open TCP
  connections are not capped. (New proposal.) *(default)*
- **B.** Replace or wrap the server so TCP connections are capped before leaving the proof-of-concept stage.

**Answer:** A
**Notes:**
**Authorises:** recording the limit or deviation and implementing it in D1.

### Q32 [BEFORE RUN: F5, G5] Foreground service type and API version
- **A.** Service type `specialUse` with a written justification; confirm it on the test device. Keep the GitHub API
  version pinned at `2022-11-28` and review it before release. *(default)*
- **B.** Other service type or API version (state it).

**Answer:** A
**Notes:**
**Authorises:** the manifest declaration and recording both values in the specification.

---

## Part 7: Data retention and persistence

### Q33 [BLOCKING: B11, F4, B9] What may be persisted? (`RTB-07`)
- **A.** Persist only bounded metadata: request ID, operation fingerprint, state, timestamps and the target identifiers
  needed to reconcile or audit. Never persist tool input, file content, response bodies or stored results. Clarify
  `RTB-07` to say so, consistent with `RTB-D06`. Stored results for replay stay in memory. *(default)*
- **B.** Persist no request records at all, only audit events. Unknown outcomes after restart go to manual handling.

The optional SAVE-SESSION-CONTENT feature in `RTB-07` is not part of this plan under either option.

**Answer:** A
**Notes:**
**Authorises:** the `RTB-07` clarification and building B11 and F4 to it.

### Q34 [BLOCKING: B8] Duplicate detection window (`retentionWindowMillis`)
- **A.** 24 hours, which exceeds the longest session in Q08. (New proposal.) *(default)*
- **B.** 14 days, matching audit retention.
- **C.** Other value.

**Answer:** A
**Notes:**
**Authorises:** setting the value and completing B8.

---

## Part 8: XGN alignment

### Q35 [CONFIRM] Phase E departures
The plan departs from XGN on: contracts, lifecycle and errors (v2); digest instead of XGN-31 signature; Gitana
bootstraps the branch; no turn gates or `batch`; idempotent existing pull request; 300 second request expiry; v2 audit
retention; relay POST routes deferred.

- **A.** Accept all departures. If Q11, Q14, Q15 or Q21 change one, update the table to match. *(default)*
- **B.** Reject one or more (name them).

**Answer:** A
**Notes:**
**Authorises:** keeping or updating the departure table.

### Q36 [CONFIRM] Inconsistencies inside the XGN documents
Noted earlier: who creates the first branch (XGN-DEC-047/048 against the plan's rule); whether the pairing code
reaches the agent (XGN-03 against XGN-05); approval time (XGN-06 against XGN-21); post-dispatch cancel and expiry;
no mention of `TaskContract`.

- **A.** Leave XGN unchanged in this plan and list them for a separate XGN pass. They do not block work. *(default)*
- **B.** Fix them alongside the Phase A records.

**Answer:** A
**Notes:**
**Authorises:** A, one follow-up list in the repository. B, edits under `docs/xgn/`.

---

## Part 9: Execution order, quality and release

### Q37 [BLOCKING: S3 onward] Defects found in review
From code reading, not yet reproduced by tests: a cancelled request can still be dispatched after a later approval;
`BridgeService.submit` maps every failure, including unknown outcome, to `FAILED` and catches coroutine cancellation.

- **A.** Fix both first, each starting with a failing test, before any Phase S bootstrap work. *(default)*
- **B.** Fix them during the normal Phase B Standard 2 pass.

**Answer:** A
**Notes:**
**Authorises:** changes to `bridge/core` and its tests.

### Q38 [BLOCKING: sequencing] Order of work and Coding Standards
- **A.** Record decisions; Q37 fixes; Standard 2 for Phases B, then C, then D (including D rework); Phase S; Phase E;
  Phase F; G1 to G4. Existing stage gates apply: one stage per pass, none skipped. New files start at Standard 1.
  Security-critical new code (S5, E2, E8) reaches Standard 2 before G1 or G2. *(default)*
- **B.** Reach the sample task first at Standard 1 and do Standard 2 afterwards, with tests needed for G1 to G3 only.
- **C.** Other order (state it).

**Answer:** A
**Notes:**
**Authorises:** that work order, within Part 10 limits.

### Q39 [BEFORE RUN: release] Technical and security review
- **A.** Not required to run the proof of concept on a private sandbox repository. Required, with named reviewers and
  outcomes recorded, before the specifications leave draft or any production use. They stay `2.0-draft` until then. *(default)*
- **B.** Security review of Phases S and E is required before G5.

**Answer:** A
**Reviewer names, if known:**
**Authorises:** recording the release gate.

### Q40 [BEFORE RUN: G5] Live test resources
- **A.** A new private repository used only for testing; a fine-grained token limited to it (contents and pull requests
  read/write), entered only on the device; your own test phone. *(default)*
- **B.** An existing repository or different arrangement (describe it).

**Answer:** A
**Test repository (`owner/name`):**
**Phone model and Android version:**
**Chat app(s) to probe in E9:**
**Notes:** will provide before G5 run.
**Authorises:** naming these in the G5 evidence plan. It does not authorize live operations (see AUTH-5).

---

## Part 10: Authorisations and clearance

Answer each with `YES` or `NO`. Blank means `NO`. The default shown is a recommendation only.

| ID | Authorisation statement | Default | Your answer |
|---|---|---|---|
| AUTH-1 | I authorize Claude to record my answers in the specifications, schemas, exit tasks and plan on a new branch, and to open a pull request. | YES | YES |
| AUTH-2 | I authorize implementation of Phases B, C, D, S, E, F and G1 to G4 (code and tests), on branches with pull requests, following my answers and the plan's dependencies. | YES | NO |
| AUTH-3 | I authorize adding the dependencies approved in Q26 and Q28 to Q30, plus the test tooling those tasks require, with each listed in its pull request. | YES | YES |
| AUTH-4 | I authorize Claude to merge pull requests without my separate approval. | NO | NO |
| AUTH-5 | I authorize live operations against GitHub with a real token, or on a physical device, performed by Claude. | NO | NO |
| AUTH-6 | I authorize Claude to deploy to Cloudflare or use Cloudflare credentials. | NO | NO |

**Limit on AUTH-2 (for example "Phases B to D only"):**

### Plan clearance

Select one:

- **A. CLEARED.** Once every [BLOCKING] question is answered and recorded, the plan is cleared for the work authorized
  above. *(recommended)*
- **B. CLEARED WITH CONDITIONS.** List them below.
- **C. NOT CLEARED.**

A task whose [BLOCKING] question is still open is not cleared, whatever is selected here. If answers conflict with each
other or with a specification, the affected tasks stay blocked until you resolve the conflict.

**Clearance selection:** A
**Conditions:**

**Owner name:** Douglas J. Wendell
**Date:** 28 Nov, 2026
**Signature or typed confirmation:**
Douglas J. Wendell
