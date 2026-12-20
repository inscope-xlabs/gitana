# Staged execution and the task permission envelope (ADD-015)

**Status:** `Proposed`. Nothing here is built, authorised or approved. It changes the attempt and delivery state
machines, so it should be settled **before** P0.2 (transition tables) is written. Where the owner has not yet answered,
a default is shown and marked **Open**.

**Purpose.** Let one task, before anything is committed, be handed to several agents in different roles, each result
passing a gate, with operator sign-off at each gate unless a permission envelope waives it.

## 1. Owner rules (2026-12-19)

1. Operator sign-off is required at every stage and at the end. It can be skipped only where a valid **task
   permission envelope** allows.
2. A rejected gate cannot be a deliverable. Its output is rolled back and a new attempt is executed.
3. A passed gate is never rolled back. Once a role's deliverables are accepted, that role cannot be executed again
   **under the same contract revision**.
4. At any gate or stage the task contract can be updated. All deliverables of previous passed gates remain.
5. A **contract update resets all roles**: every role may run again under the new revision.
6. Later roles can only review and advise, propose a contract update, or (as the producer, after a reset) revise the
   candidate. The producer role is the only path that changes the candidate.

## 2. Model

### 2.1 Candidate

The **candidate** is the repository base plus the accepted patch sets, in order. It is held by Gitana and **not
committed** until the final sign-off. Every stage's patch is relative to the candidate at that point. Rejecting a stage
therefore changes nothing but the record.

### 2.2 Stage

A stage has a role, a kind and a gate.

| Field | Meaning |
|---|---|
| `role` | A name the operator chooses: producer, reviewer, security reviewer, and so on |
| `kind` | `produce` (may change the candidate), `review` (read-only; returns a structured report), `advise` (read-only; returns notes and may propose a contract update) |
| `delivery` | The stage's own delivery manifest and mode policy (ADD-014), so a reviewer's deliverable is a report, not a patch |
| `gate` | `blocking` or `advisory` |
| `signoff` | `operator` (default) or `envelope` (see §3) |
| `independence` | Whether the role is given earlier roles' notes (`context`) or only the candidate and the contract (`blind`) |

Only `kind = produce` may submit a patch. A review or advise stage that submits a patch is refused.

### 2.3 Stage states

```text
PENDING ─► RUNNING(n) ─► SUBMITTED ─► CHECKED ─► AWAITING_SIGNOFF ─► ACCEPTED   (locked for this revision)
                │             │           │              │
                │             └───────────┴──────────────┴──► REJECTED ─► (rolled back) ─► RUNNING(n+1)
                └─ attempts used up ──────────────────────────────────────► EXHAUSTED ─► operator decides
CHECKED ─► ACCEPTED_BY_ENVELOPE    (only when a valid envelope covers this stage; recorded as such)
```

- `CHECKED` is Gitana's own checks (admission, manifest levels, validation). A failure there is a rejection without
  sign-off.
- `REJECTED` marks the attempt's output as rejected. It is never applied. The role is **not** locked, because only an
  accepted stage locks a role.
- `EXHAUSTED` means `max_attempts` for the stage was reached. The operator can abort the task, or update the contract.
- `ACCEPTED` and `ACCEPTED_BY_ENVELOPE` are terminal for that revision.

### 2.4 Task level

`... ─► FINAL_SIGNOFF ─► COMMITTING ─► COMMITTED`, and `ABORTED` as a terminal state reachable from any non-committed
state. Final sign-off is operator or envelope, as for a stage. The commit is atomic on the composed candidate.

### 2.5 Contract revisions

- A contract update creates a new revision that supersedes the old one. The chain is append-only.
- Every accepted patch set records the revision it was accepted under. (#124 already ties patches to their revision.)
- A revision **can** change stages not yet passed, add stages, and change the manifest and mode policy for remaining
  stages. It **cannot** alter, remove or reorder a passed stage or its deliverables.
- A role proposes an update; it does not make one. Only the operator, or an envelope that permits that kind of change,
  freezes a revision. **Open (Q3).**
- A reset (rule 5) makes every stage runnable again under the new revision. Passed stages stay in the record and the
  lineage.

### 2.6 Do earlier passes still count after a reset? (Open, Q-A)

A reviewer that passed the candidate under revision 1 has not seen a candidate that a producer then revised under
revision 2.

- **A (default).** The final commit needs every gate to pass again under the **latest** revision. Earlier passes stay as
  history and certify nothing about the new candidate. A contract update may waive named gates; the waiver is signed by
  the operator (or covered by an envelope) and recorded.
- **B.** Earlier passes still count unless the update says otherwise.

### 2.7 Layered or frozen? (Open, Q2)

- **Layered (default).** After a reset, a producer stage may change a file that an earlier stage accepted. The earlier
  patch set stays in the lineage; the new one layers on top. The contract update names the files it reopens.
- **Frozen.** Accepted files can only be added to.

## 3. The task permission envelope

### 3.1 Definition (owner)

A **signed manifest** holding one or more permissions that Gitana may use **in place of** operator in-the-loop
approval. It is optional, not specific to one task, and is attached to a task before it is provisioned, like a PAT.

### 3.2 Shape (proposed)

```json
{
  "envelope": "bbranch-permission-envelope",
  "version": 1,
  "envelope_id": "env-…",
  "issued_by": "github:<id>:<login>",
  "issued_at": "…", "expires_at": "…",
  "scope": { "repositories": ["owner/name"], "write_roots": ["exceptions/"], "max_files": 60, "max_total_bytes": 400000 },
  "permissions": [
    { "action": "accept_stage", "roles": ["reviewer"], "kinds": ["review", "advise"], "max_uses": 5 },
    { "action": "accept_stage", "roles": ["producer"], "when": "all_checks_pass" },
    { "action": "accept_contract_update", "changes": ["add_stage", "edit_manifest_remaining"] },
    { "action": "final_signoff", "when": "all_gates_passed" }
  ],
  "signature": { "alg": "…", "key_id": "…", "value": "…" }
}
```

It holds **no token and no secret**. A GitHub token stays where D-03 B puts it.

### 3.3 Rules

- **Attach before provisioning.** The envelope's ID and digest are written into the frozen contract (and so into the
  contract digest). A task has at most one envelope.
- **Gitana verifies it** at attach time and again **at each use**: signature, issuer, expiry, scope against the task,
  remaining uses. Failure means the stage falls back to operator sign-off. It never fails open.
- **Never covered by an envelope:** the actions in `policy.protected_actions` (merge, bypass checks, change policy,
  force push, and so on), attaching or widening an envelope, and anything outside the envelope's scope.
- **No self-escalation.** An agent cannot change, attach or widen an envelope, and an envelope cannot authorise a change
  to an envelope. Changing the envelope on a task needs a contract revision signed by the operator in the app.
- **Visible.** A stage accepted by an envelope is shown and recorded as "accepted by envelope `<id>`", never as an
  operator action (UI-4).
- **Revocable.** The operator can revoke an envelope. A revoked envelope covers no further stage. Accepted stages stay
  accepted (rule 3).
- **Conditions.** `when: all_checks_pass` means Gitana's checks only. Quality judged by an agent never counts as a
  condition: a reviewer's "approved" is an opinion (untrusted text), not a pass.
- **Bounded.** `max_uses` and `expires_at` apply per envelope, across tasks.

### 3.4 Open design points (Q-B)

1. **Who signs and how.** Proposed: an Android Keystore key held by the operator's app, verified offline; the public key
   id is in the envelope. Other device or team signing needs a key-distribution design that this pilot does not have.
2. **Portability.** Is an envelope importable on another device, like a task package? If yes, it needs a trust
   anchor for the issuer.
3. **Where envelopes are managed.** A section in the options menu, not the task screen.

## 4. Handoff and ledger

- Each stage's handoff states its role, kind, what it may and may not change, the candidate it starts from, and (if
  `context`) the earlier notes, labelled as untrusted text.
- The audit ledger records, per stage: role, kind, attempt, patch set digest, contract revision, outcome, and who
  accepted it (`operator` or `envelope:<id>`). The ledger chain already covers lineage.

## 5. Impact

Contract (stage plan, envelope reference and digest), transition tables (P0.2), attempt and delivery states (spec
§7.3 and §7.4), `PatchAdmissionService` (stage kind, candidate base), the candidate store (new), `DeliveryManager`
(commit composed candidate), ADD-014's manifest per stage, the wizard (stage plan, envelope picker), the task screen
(stage timeline, sign-off actions), the handoff builders, the ledger, and a new envelope store and verifier.

## 6. Proposed work packages (none authorised)

| ID | Work | Depends on |
|---|---|---|
| SX-1 | Owner approval of this design; answers to Q2, Q3, Q-A, Q-B | — |
| SX-2 | Stage states and revision rules in the P0.2 tables | SX-1 |
| SX-3 | Candidate store and layered patch sets | SX-2, P3.1 |
| SX-4 | Stage plan in the contract; stage-kind enforcement | SX-2, ADD-014 DM-2 |
| SX-5 | Envelope format, verifier, store, attach before provisioning | SX-1 |
| SX-6 | Sign-off actions, envelope acceptance, timeline UI | SX-3, SX-5 |
| SX-7 | Handoff per stage and ledger fields | SX-4 |

**Sequencing.** SX-2 belongs in P0.2, which is the next document to write. The rest should land with or after P3.1.
SX-5 is independent and can start earlier.

## 7. Open questions for the owner

- **Q2:** layered (default) or frozen?
- **Q3:** roles propose and the operator freezes (default), or may a role freeze a revision within an envelope?
- **Q-A:** after a reset, must every gate pass again under the latest revision (A, default), or do earlier passes count (B)?
- **Q-B:** signing (Keystore, offline, default), portability, and who may issue an envelope.
- **Q-C:** how many stages and roles are typical? A pipeline of two to four stages needs no extra scheduling design.
- **Q-D:** may two stages run in parallel (for example two reviewers), or strictly in sequence (default)?

## 8. Exit check

- [ ] Owner has approved the design and answered §7.
- [ ] P0.2 tables include the stage states, the revision rules and the sign-off sources.
- [ ] Tests: a rejected stage leaves the candidate unchanged; an accepted stage cannot run again in its revision; a
  contract update resets roles and keeps accepted patch sets; a review stage that submits a patch is refused; an
  expired, revoked, out-of-scope or tampered envelope falls back to operator sign-off; a protected action is never
  covered; an envelope cannot attach or widen an envelope.
- [ ] Final commit under rule A is refused unless every gate passed under the latest revision.
