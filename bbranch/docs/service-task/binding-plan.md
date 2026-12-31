# RORG Access — Build Branch Binding Plan

**Status:** Sample for review  
**Source plan:** `bbranch/docs/class-alignment/RORG access implementation plan.md` (baseline `main` @ `6100030`)  
**Date:** 2026-12-30  

This binding translates the source plan into the exact shape expected by a reusable Build Branch service task. It does not replace the source plan; it is the stable contract the agents read on every run.

## 1. Rules that apply to every item

- One numbered item (or one clearly bounded slice of it) per Build Branch task.
- Coding Standards: work C → B → A. Only executed checks count as evidence.
- Before editing any file, search the repository for every existing reference.
- Delivery mode is declared at task creation and must be respected. Items marked “any” accept the mode selected by the operator; items with restricted modes refuse incompatible agents.
- On completion the agent must update the completion register, any decision/issues registers touched, and emit a task report.
- Phase exit requires: all items in the phase Done, exit tests green, Build Debug APK workflow green on the reviewed commit, lint clean for changed files, and operator approval.

## 2. Delivery-mode matrix (initial)

| Mode              | Class C | Class B | Class A | Notes |
|-------------------|---------|---------|---------|-------|
| diff / text       | Yes     | Yes     | Yes     | Default for Phase 1 foundations |
| git_push session  | No      | No      | Yes     | Requires Gate 2.1 |
| Surface Link v3   | No      | Yes*    | Yes     | * after 3.5 |
| Direct RORG link  | No      | Yes*    | Yes     | * after OD-6 / 3.5 |

## 3. Phase 1 — Foundations, diff and text

| ID  | Work summary | Depends on | Allowed modes | Required register writes | Exit contribution |
|-----|--------------|------------|---------------|---------------------------|-------------------|
| 1.1 | Inventory every creation, handoff and intake path; record decisions | — | any | completion, decisions | Inventory complete |
| 1.2 | Method registry (four identifiers + class table); unbuilt methods unavailable | 1.1 | any | completion | Registry present |
| 1.3 | New contract version, legacy mapping, package export/import | 1.2 | any | completion | Migration works |
| 1.4 | Method selection by level; declared class at handoff | 1.2 | any | completion | Selection enforced |
| 1.5 | Access profile store, default gateway, read scope | 1.1 | any | completion | Profile store live |
| 1.6 | Numbered handoff folder, index tiers, short chat message, prior patches | 1.4, 1.5 | any | completion | Handoff index works |
| 1.7 | Class-based handoff, paste file selection, numbered parts, direct access | 1.6 | any | completion | Class handoff works |
| 1.8 | Diff and text adapters → one candidate-delivery record | 1.3 | any | completion | Adapters produce record |
| 1.9 | Persist method, class, evidence, outcome; revoke on state change | 1.8 | any | completion | Ledger + revoke works |

**Phase 1 exit tests** (must all pass before Phase 2 is opened)

- Full class × method matrix enforced at publication, handoff and intake.
- Contracts 1.1–1.3 keep digests and gain no method.
- INV-01–18, 20, 21 pass (except Class B link cases).
- Stale baseline / out-of-scope path / malformed envelope change nothing.
- Restart during apply ends in a known recoverable state.

## 4. Phase 2 — git_push session (outline)

Gate 2.1 must be confirmed on target Class A agents before any 2.x item is claimed.

| ID  | Work summary | Depends on | Allowed modes | Notes |
|-----|--------------|------------|---------------|-------|
| 2.2 | Surface Link slice (pairing, request, status) | 2.1 | A | bridge/, relay/ |
| 2.3 | Gateway one-time delivery + revocation | 2.1 | A | New Worker |
| 2.4 | Session state machine + durable store | Phase 1 | A | GitPushSession |
| 2.5 | Provisioning screen (stages, elapsed, resume) | 2.4 | A | |
| 2.6 | Repo create, PAT paste/checks, seeding | 2.4, 2.5 | A | |
| 2.7 | Approval screen, fingerprint, RSA-OAEP, agent script | 2.2, 2.3, 2.6 | A | |
| 2.8 | Commit pinning, path checks, approval, transfer | 2.6 | A | |
| 2.9 | Revoke, delete, deadline, recovery; retire direct push | 2.7, 2.8 | A | |

Session states and exit tests are as stated in the source plan.

## 5. Phase 3 — Surface Link, release (outline)

Items 3.1–3.8 follow the source plan. Delivery modes expand after 3.4 / 3.5. Private-only restriction and Dossier adapters close the phase.

## 6. Open decisions that block progress

Any item that depends on an unresolved OD-* must be left Blocked with a precise pointer to the decision. The agent must not invent answers.

Current ODs referenced by the source plan: OD-1–5, 7–9, 11 (Phase 1), OD-10 (Phase 2), OD-6 (Phase 3).

## 7. Register obligations (every run)

- Update `completion-register.md` (or its live counterpart) with claim, status transition, evidence links, and any residual risk.
- Surface new decisions or issues into the appropriate register.
- Emit a filled `task-report-template.md`.

## 8. Change control

This binding plan itself is changed only by an explicit, reviewed task. Agents executing the service task treat it as read-only.
