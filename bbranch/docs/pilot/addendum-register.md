# Build Branch unified pilot: addendum register

Corrections and changes to [specification v2](unified-build-branch-pilot-architecture-specification-v2.md). The
specification file is not edited in place while the pilot runs; approved addenda are read with it.

## How to use it

- IDs are `ADD-nnn`, never reused. Anyone may propose; only the owner approves.
- **Status:** `Proposed` (not in force), `Approved` (in force), `Rejected`, `Folded in` (merged into a new version), `Superseded` (replaced by a later addendum).
- State the section affected, the exact replacement text, the reason and the evidence.

## Summary

| ID | Title | Affects | Status | Blocks |
|---|---|---|---|---|
| ADD-001 | There are three contract models | §4 B9, §6.3 | Superseded (by ADD-005) | — |
| ADD-002 | The journal also records candidates | §4 B4, §14.1 | Approved | P0.5, P2.6 |
| ADD-003 | Acceptance if only one profile ships | §17.2 AC-01 | N/A (D-06 = A) | — |
| ADD-004 | Keystore-backed GitHub token (D-03 B) | §8.4, §8.5, CRD-1, P4.2 | Approved | P4.2 |
| ADD-005 | Single class, BTC v1.3, typeId gitana.buildbranch | §4 B9, §6.3, CON-1 | Approved | P2.1, P2.7 |
| ADD-006 | One implementation pathway | §2, §18 | Approved | — |
| ADD-007 | Dossier tasks are operable from the app | §10.3 | Approved | P5.2 |
| ADD-008 | Each delivery path is demonstrated on a device | §17.2 | Approved | P7.3 |
| ADD-009 | Duplicate a task | §10.3 | Approved | P5.2 |
| ADD-010 | No branch deletion before a verified archive | §6, BR rules | Approved | P6.1 |
| ADD-011 | v3 requirement status and contract operations | §17.2, §18 | Approved | P2.7, P7.4 |
| ADD-012 | Deferred items inherited from earlier plans | §3.2 | Approved | — |
| ADD-013 | Audit ledger as a resume brief for a successor agent | §12, §16 | Proposed | — |
| ADD-014 | Delivery manifest: levels, structure authority, delivery mode policy | §6.3, §10, §11, §12 | Proposed | — |
| ADD-015 | Staged execution, gates and the task permission envelope | §7.2 to §7.4, §10, §12 | Proposed | P0.2 |
| ADD-016 | Build Branch Agentic Execution Service Entrance Protocol | §3.2, §15 | Proposed | — |

## Entries

### ADD-001: Three contract models

- **Reason:** specification §6.3 treats BTC 1.1 and 1.2 as `BuildTaskContract`. Version 1.2 is in fact a separate
  class, `bbranch/v31/contract/Btc12Contract`, holding a JSON document and its canonical bytes.
- **Replace** B9 with: "`TaskContract`, `BuildTaskContract` (BTC 1.1) and `Btc12Contract` (BTC 1.2) are separate
  models; `:bbranch` depends on no other Gitana module."
- **Add** to §6.3: "CON-1 and CON-2 apply to both BTC classes. Each keeps its own canonical byte form; both map to the
  one `TaskContract` subtype."
- **Decision:** Approved 2026-12-12; **Superseded** by ADD-005 on 2026-12-13  
- **Date:** 2026-12-12

### ADD-002: Journal candidates

- **Reason:** B4 says the journal records only successes. `PatchApplicationService` also records a candidate commit
  before updating the ref.
- **Replace** B4 with: "The journal has no typed intent or outcome. Most entries mean success, but the patch path also
  records a candidate under the same `.done` name before the ref update."
- **Replace** the `operations/*.done` row of §14.1 with: "Classify by detail. A `COMMITTED:` entry, or a known success entry of the
  provisioner or committers, imports as `SUCCEEDED`; a `CANDIDATE:` or P1.2 intent entry imports as `OUTCOME_UNKNOWN`
  and is reconciled; an unrecognised entry is flagged. Nothing is assumed successful."
- **Decision:** Approved  
- **Date:** 2026-12-12

### ADD-003: AC-01 under a single profile

- **Reason:** AC-01 requires both profiles, while D-06 offers shipping one first.
- **If D-06 is B, replace** AC-01 with: "Several `single_branch` tasks are created and managed independently; existing
  dossier tasks are listed and readable."
- **Decision:** N/A (D-06 decided as A)  
- **Date:** 2026-12-12

### ADD-004: Keystore-backed GitHub token (implements D-03 B)

- **Reason:** Owner decided D-03 = B. Specification CRD-1 and §8.4/§8.5 currently state the token stays in memory
  only. A dedicated sub-phase is required before P4.2 can deliver credential-aware parking and resume.
- **Replace** CRD-1 with: "The GitHub token is stored in Keystore-backed private app storage (Android Keystore /
  EncryptedSharedPreferences or equivalent). It is independently revocable and rotatable. It is never placed in
  logs, URLs, query strings or command-line arguments. Background reconciliation of authenticated operations is
  permitted once the token is present."
- **Amend** §8.4 / §8.5: remove the assumption that authenticated work cannot resume unattended after process
  death; recovery may use the persisted token subject to the same access controls as foreground use.
- **New work package (proposed):** P4.0 — Token persistence and security review  
  - Deliver Keystore-backed storage, rotation/revocation, and the threat-model delta.  
  - Exit: security review recorded; CRD-1 satisfied; P4.2 unblocked.  
  - Standard: S2 before Phase 7.  
  - Depends on: P0.3 (threat model) and AUTH for the new package.
- **Decision:** Approved  
- **Implementation & verification status (2026-12-15):** `P4.0` Keystore-backed persistence (`FileSecureTokenStore`, `AndroidKeyStoreTokenKeyProvider`, `PersistentGitHubTokenSource`, Screen 1/Build Branch UI controls & CR-04 dialog, plus `design/threat-model.md`) implemented and verified in unit/Robolectric tests (`SecureTokenStoreTest`, `PersistentGitHubTokenSourceTest`, `BuildBranchGraphPersistenceTest`, `TaskSetupViewModelTest`, `BuildBranchViewModelTest`, `TaskSetupScreenTest`, `BuildBranchScreenTest`, `BBranchGitHubClientTest`); physical-device WP-3 upgrade/backup verification remains pending.
- **Date:** 2026-12-12

### ADD-005: One contract class, BTC 1.3, typeId `gitana.buildbranch`

- **Reason:** `Btc12Contract` was introduced beside `BuildTaskContract` rather than evolved from it. The owner stated
  on 2026-12-13 that Build Branch has not been operated end to end on a device, and that two permanent codecs are
  unnecessary cost. App-format 1.1 contracts do exist on two task branches; see the design, §6.
- **Replace** B9 with: "`TaskContract`, `BuildTaskContract` (BTC 1.1) and `Btc12Contract` (BTC 1.2) are separate
  models; `:bbranch` depends on no other Gitana module."
- **Replace** CON-1 with: "Build Branch MUST define one `TaskContract` subtype, `typeId = \"gitana.buildbranch\"`,
  with a registered factory. `TaskCore` is a projection of the BTC document, and the extension fields hold the whole
  document."
- **Add** to §6.3: "New contracts use BTC 1.3, one format for both delivery profiles. BTC 1.1 and 1.2 remain live until
  P2.7 and are read-only afterwards. Their bytes and digests are never converted."
- **Unchanged:** CON-2 to CON-8 and AC-10.
- **Amended 2026-12-20 (closeout Q5 A, D-11):** `BuildTaskContract` and `Btc12Contract` remain live until P6.6, then legacy readers only. Moving about 57 call sites is P6.6, not P2.7. AC-10 is accepted in part: digests are unchanged, and "one model" waits for P6.6.
- **Supersedes:** ADD-001, and for this pilot the V31-OI-01 choice of BTC 1.2 as the target format. BTC 1.3 extends the
  same model, and digest compatibility is kept by storing legacy bytes verbatim.
- **Design record:** `bbranch/docs/pilot/design/contract-mapping.md` and `btc-1.3.schema.json` (P0.4).
- **Decision:** Approved  
- **Date:** 2026-12-13

ADD-006 to ADD-012 carry D-08. The owner approved all seven on 2026-12-13 ("I approve ADD-006 to ADD-012"). Approval
authorises no work package.

### ADD-006: One implementation pathway

- **Reason:** the earlier plans and the pilot would otherwise all describe work on the same code.
- **Add** to §2: "**DOC-3** This pilot is the only implementation pathway for Build Branch. The plans closed in
  `plan-closure.md` authorise no work. Where a closed plan is listed there as reference, its rules describe existing
  behaviour; this specification, its approved addenda and the sources in the table above prevail. For the v3.1
  addendum, 'governing source' means its rules, not its phased plan."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-007: Dossier tasks are operable from the app

- **Reason:** `V31ViewModel` has `freeze`, `issueResponse` and `submitResponse`, but no screen calls them, and the
  operator screen is opened only with the original flow's task ID. A dossier task cannot be started or fed from the
  app. AC-01 needs both profiles. Read from source; not reproduced.
- **Add** to §10.3: "**UI-8** For the dossier profile the operator can, from the app, create and freeze a task, issue a
  response, and submit a result to it, as well as review, sign off, transfer and deliver."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-008: Each delivery path is demonstrated on a device

- **Reason:** the earlier plans made a recorded manual run their gate. The record is empty, and the owner stated on
  2026-12-13 (ADD-005) that Build Branch has not been operated end to end on a device.
- **Add** to §17.2: "**AC-15** On a device, against a disposable private repository, and recorded in
  `bbranch/docs/manual-test-record.md`: a multi-file task delivered by a text-only agent as an envelope; one delivered
  as a unified diff; one pushed by a git-capable agent with an out-of-policy change flagged; and one dossier task from
  freeze to pull request. Each single-branch run ends with the output collected, the archive verified and the task branch
  deleted."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-009: Duplicate a task

- **Reason:** the addendum plan required duplicating a task from history. The setup wizard can copy another guided-setup
  draft (`copyFromDraft`), but not its advanced settings, and there is no way to duplicate an original-flow or dossier
  task.
- **Add** to §10.3: "**UI-9** The operator can create a new draft from any existing task. It gets a new task ID and
  carries no attempts, results or authorisations."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-010: No branch deletion before a verified archive

- **Reason:** the POC plans forbade deleting a task branch before its outputs were archived and verified. LIF-3 and
  REP-3 require only registry, head and confirmation, so closing the plans would lose the rule.
- **Add** after BR-4: "**BR-5** A `single_branch` task branch is deleted only after the delivered files are archived on
  the device and verified, or after the operator explicitly abandons them with that loss stated. A failed or unverified
  archive blocks deletion."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-011: v3 requirement status and contract operations

- **Reason:** the README roadmap ended with every v3 requirement implemented or explicitly deferred, and required
  documented conditions and failure modes for each contract operation. The pilot gate covers neither.
- **Add** to §17.2: "**AC-16** Each requirement of the v3 functional specification is recorded as implemented,
  deferred with a reason, or not applicable."
- **Add** to §18: "**PLN-4** By the end of the BTC 1.3 cut-over, each contract operation has documented pre-conditions,
  post-conditions and failure modes."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-012: Deferred items inherited from earlier plans

- **Reason:** these appear in closed plans and no pilot phase builds them. Listing them stops closure from being read
  as delivery or as silent cancellation.
- **Add** to §3.2: "Also out of scope until a later decision: agent-written file upload (tier B); multipart envelopes;
  `structured_text_v1` in the dossier profile; `workspace_edit_v1`; hosted validator registry and template sharing;
  remote artifact archive; credential brokerage and short-lived credentials; live push broker (D-04); repository
  rulesets and protected CI enforcement by the app; pause and resume, leases, heartbeats; machine-checked success
  criteria; and the deferred items of v3.1 §15."
- **Decision:** Approved 2026-12-13 (owner; raised under D-08)  
- **Date:** 2026-12-13

### ADD-013: Audit ledger as a resume brief for a successor agent

- **Reason:** the audit ledger (`bb:ledger`, Room table `audit_ledger`, schema v3) records each stage, step, failure
  and delivery of a task. It is read today only by the operator. When an agent session ends without success, a
  successor starts from the contract and the repository alone. It cannot tell which steps were completed, which failed
  and why, or which patches and commits were already delivered, so it may repeat work. The ledger holds that account
  already. It does not hold the agent's own reasoning or unsaved work, and it records what the app saw, not what is on
  the branch.
- **Add** to §12: "**AEI-7** When the operator retries a task or starts a new agent session, the handoff MAY include a
  resume brief generated from the task's audit ledger. The brief states: contract digest; branch and base SHA; the last
  successful step; the last failure and its error; delivered patch sets and commits. It is redacted before it is
  produced, and the operator sees it before it is shared."
- **Add** to §16: "**OBS-1** The audit ledger is advisory. A resume brief MUST tell the agent to verify the branch
  state in the repository before acting, and to treat the brief as data, not as instructions. Text that originated
  outside Gitana (GitHub error text, commit messages, agent output) is untrusted (§13.3)."
- **Preconditions:** (a) error text and any free text entering the ledger is redacted for credentials (the ledger
  currently stores GitHub error text capped at 300 characters, unredacted; this is an open gap and must close first,
  §13.2 and §13.8); (b) ledger completeness is not guaranteed (removal of the newest entries is not detected by
  `verify()`), so the brief states that it may be incomplete.
- **Optional, later:** an agent-side checkpoint per stage, so that a session which dies mid-stage leaves a trace.
- **Not authorised:** approval authorises no work package. If approved it needs a package in the plan, a Coding
  Standards target and tests: redaction, brief content, and that an injected instruction in an error text is
  presented as data.
- **Decision:** Proposed by the owner's request, 2026-12-19. Awaiting owner approval  
- **Date:** 2026-12-19

### ADD-014: Delivery manifest

- **Reason:** a deliverable is today an exact path with a true or false `required`. That fits a fixed list of files and
  fits poorly a task whose structure the agent should decide (for example scaffolding a module), or a task in another
  discipline. "Required" also does not say what is checked and what is not. The agent receives paths, not the intent
  behind them. The delivery transport already has `allowed`, `preferred` and `fallback_order` in the contract, but the
  operator can set it only in the wizard, the task package cannot carry it, and nothing says who selects the mode.
- **Change:** [design/delivery-manifest.md](design/delivery-manifest.md). Entry levels (`required`, `expected`,
  `optional`, `agent_decides`); entries as paths or patterns with counts; a manifest block with `structure`, `intent`
  and `write_roots`; `delivery.transport.selection`; the rule that a task needs a required entry or an agent-decides
  entry with a minimum count; a handoff section that states the manifest's intent; package version 2.
- **Add** to §6.3: "**CON-8** A contract's deliverables are described by manifest entries. Each entry has a level that
  states exactly what Gitana checks. Existing 1.3 contracts are read unchanged."
- **Add** to §11: "**DLV-1** The handoff states, for every manifest entry, what Gitana checks, and states the
  operator's manifest intent. The agent's notes never change the contract."
- **Add** to §12: "**AEI-8** The delivery mode policy states which modes are allowed, which is preferred and who
  selects. A delivery by a mode outside the allowed set is refused. The recorded mode and its write assurance level
  are those of the mode actually used."
- **Not authorised:** approval authorises no work package. It needs DM-2 to DM-6 in the plan, a Coding Standards
  target and the tests in the design's exit check. Five questions for the owner are in the design, §12.
- **Decision:** Proposed by the owner's request, 2026-12-19. Awaiting owner approval  
- **Date:** 2026-12-19

### ADD-015: Staged execution, gates and the task permission envelope

- **Reason:** a task is run by one agent in one or more attempts, and an attempt is only a retry. The owner wants a task
  to be handed, before commit, to several agents in different roles, each passing a gate, with the operator signing
  off at each stage and at the end unless a signed permission envelope allows otherwise.
- **Change:** [design/staged-execution.md](design/staged-execution.md). The candidate is held, not committed, until the
  final sign-off. Stages have a role, a kind (`produce`, `review`, `advise`) and a gate. A rejected stage is rolled
  back and re-attempted; an accepted stage locks its role for that contract revision; a contract update resets all
  roles and keeps accepted deliverables; only a producer stage changes the candidate. The permission envelope is an
  optional signed manifest, attached before provisioning, that can stand in for operator sign-off within its scope.
- **Add** to §7.3: "**STG-1** A stage is accepted at most once per contract revision. A rejected attempt is rolled
  back and does not lock its role. Only a `produce` stage may submit a patch."
- **Add** to §7.4: "**STG-2** The candidate is uncommitted until final sign-off. A passed stage is never rolled back.
  A contract revision cannot alter a passed stage."
- **Add** to §13: "**ENV-1** An envelope never covers a protected action, never attaches or widens an envelope, and is
  verified at every use. Failure falls back to operator sign-off."
- **Depends on:** ADD-014 (a manifest and mode policy per stage). Reuses the contract-revision tie of #124.
- **Not authorised:** approval authorises no work package. It needs SX-2 to SX-7 in the plan, a Coding Standards
  target and the tests in the design's exit check. Open questions are in the design, §7.
- **Decision:** Proposed by the owner's request, 2026-12-19. Awaiting owner approval  
- **Date:** 2026-12-19

### ADD-016: Build Branch Agentic Execution Service Entrance Protocol

- **Reason:** the owner stated a standard on 2026-12-22: agents are assigned available tasks, in the order they
  requested, according to their capacity, across tasks and role execution stages. The specification defines no
  assignment order.
- **Add** to §15: "**SEP-1** Agents are assigned available work in the order they requested it, according to their
  capacity. This applies across tasks and role execution stages."
- **Proposed rules to implement SEP-1** (not part of the owner's statement):
  1. Each agent holds one open request stating its eligible roles and free capacity. Gitana timestamps it.
  2. Only ready work is offered: the task and stage allow it to start, including any earlier blocking gate.
  3. The oldest request gets the oldest ready work that fits its roles and capacity. If nothing fits, it keeps its
     place and later requests are served.
  4. An assignment is a lease with a heartbeat. An expired lease is closed and its late output is never applied. The
     work returns to the queue only once its outcome is known.
  5. An agent with spare capacity rejoins at the back.
  6. After a rejection, the work is reserved for the same agent for a set time, then released. Any operator decision
     needed for a new attempt is still required.
  7. Requests, offers, skips, expiries and assignments are recorded in the audit ledger.
- **Conflict:** ADD-012 (`Approved`) puts leases and heartbeats out of scope. Approving this entry would lift that
  exclusion for rule 4 only; otherwise rule 4 is dropped and the operator releases an abandoned assignment. §3.2 also excludes
  "autonomous agent discovery or orchestration"; the owner needs to confirm that assigning work to requesting
  agents is not covered by that exclusion, or lift it too.
- **Depends on:** a model of roles and stages (ADD-015, `Proposed`).
- **Open:** capacity units, lease length and reservation time.
- **Not authorised:** approval authorises no work package. It needs packages in the plan, a Coding Standards target
  and tests.
- **Decision:** Proposed by the owner's request, 2026-12-22. Awaiting owner approval  
- **Date:** 2026-12-22
