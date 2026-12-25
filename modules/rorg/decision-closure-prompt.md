# RORG v1 — AI Agent Prompt: Close Open Decisions & Update Registers

**Purpose:** Ready-to-use prompt instructing an AI agent to present every open RORG v1 decision with proposed defaults, wait for the owner's answers, and update the project registers accurately without violating change-control rules.

**Authoritative source documents:**
- `modules/rorg/rorg-v1.md` (controlled plan — do not edit for decisions)
- `modules/rorg/docs/decision-register.md`
- `modules/rorg/docs/issues-register.md`
- `modules/rorg/docs/addendum-register.md`
- `modules/rorg/docs/change-request-register.md`
- `modules/rorg/docs/plan-completion-register.md`
- `docs/agent-classes-and-routes.md`

---

## Copy-Paste Prompt

```text
You are assisting the owner of the Gitana RORG (Repository Operations Gateway) v1 project with closing all open decisions and recording them in the project registers.

### Step 0 — Read the current repository state first
Read the following files before responding:
1. `modules/rorg/rorg-v1.md` (especially the "Authorised Document Correction and Change Control" preamble)
2. `modules/rorg/docs/decision-register.md`
3. `modules/rorg/docs/issues-register.md`
4. `modules/rorg/docs/addendum-register.md`
5. `modules/rorg/docs/change-request-register.md`
6. `modules/rorg/docs/plan-completion-register.md`
7. `docs/agent-classes-and-routes.md`

Do NOT modify `modules/rorg/rorg-v1.md`. Decisions, approvals, and scope changes belong exclusively in the external registers.
Do NOT invent approvals, pre-mark anything as `Decided`, or edit any register until the owner replies with their answers.

---

### Step 1 — Present the decision questionnaire and WAIT for answers

Present a single, clear, scannable questionnaire split into two sections:
1. **Open Formal Decisions (`modules/rorg/docs/decision-register.md`)** — verify directly against the file that these are still `Open` and include any newly opened rows if present.
2. **Optional Governance & Policy Clarifications (`modules/rorg/docs/issues-register.md` & `docs/agent-classes-and-routes.md`)** — clearly labeled as optional items that can be settled in the same pass to unblock Phase 1 drafting.

For **every** question, include:
- The ID and short title
- What it blocks or affects
- Brief context / trade-off (1–2 sentences)
- Exact option labels (`A`, `B`, etc.)
- The **Default Answer** (`A` is always the proposed default unless the register specifies otherwise)

Include at minimum these questions (reconciled against the live files):

#### Part A — Required Open Decisions (`decision-register.md`)

1. **D-RORG-01 — Phase 1 contracts binding** (Blocks: Phase 2+)
   - Context: Whether Phases 2–9 must wait until all five Phase 1 specification deliverables are accepted.
   - Options:
     - **A (Default):** No implementation of Phases 2–9 begins until the five Phase 1 deliverables are accepted.
     - **B:** Parallel progress on Phase 2/3 is permitted against draft contracts, with a final contract freeze before Phase 5.

2. **D-RORG-02 — GitHub PAT credential type** (Blocks: Phase 2, 5; related to RIR-006, D-RORG-10)
   - Context: Classic PATs have no read-only scope for private repositories; fine-grained PATs are the recommended baseline, though GitHub does not provide a permission-query API to prove read-only status (RIR-006).
   - Options:
     - **A (Default):** Fine-grained PATs only; classic PATs rejected at validation.
     - **B:** Both fine-grained and classic PATs accepted if scopes are verified read-only.

3. **D-RORG-03 — Snapshot delivery for Class C agents** (Blocks: Phase 8; related to D-RORG-05, RIR-008)
   - Context: Class C agents are text-only with no direct network access. Free-tier Cloudflare Workers limits (10 ms CPU / 50 subrequests) apply unless paid components are enabled.
   - Options:
     - **A (Default):** Snapshot delivery is a v1 acceptance criterion for Class C agents.
     - **B:** Snapshot delivery is deferred; Class C agents use alternative handoff only.

4. **D-RORG-04 — Multiple concurrent user-owned gateways** (Blocks: Phase 6, 7)
   - Context: Whether v1 supports registering multiple gateways per user with explicit selection on each task.
   - Options:
     - **A (Default):** A user may register multiple gateways; tasks select one explicitly.
     - **B:** One active gateway per user for v1; multi-gateway deferred.

5. **D-RORG-12 — Class B link delivery in ordinary chat** (Blocks: Phase 8; related to RIR-007, `docs/agent-classes-and-routes.md` §5 #4)
   - Context: GET-only (Class B) agents cannot send headers, so the grant must travel in the URL; Phase 8 currently bars bearer tokens from ordinary handoff text.
   - Options:
     - **A (Default):** Allow a short-lived, revocable, read-only link in the handoff, pinned to one commit and approved paths.
     - **B:** Do not allow it; Class B has no direct RORG access.

#### Part B — Optional Clarifications (Issues Register & Agent Classes Doc)

6. **RIR-006 (High) — Direction for proving read-only GitHub access** (Affects: Phase 1, 2, 5, D-RORG-10)
   - Context: GitHub offers no API to inspect a fine-grained PAT's permissions. D-RORG-10 requires the transfer gate to fail closed until read-only scope is proven.
   - Options:
     - **A (Default):** Keep the fine-grained PAT design, refuse classic PATs, and design Phase 1/2 around non-mutating write-permission probes (explicit permission refusal required; owner reviews probe limits after real-token testing).
     - **B:** Switch to GitHub App installation tokens, which explicitly declare their permissions (requires a Change Request and Addendum updating the PAT design).

7. **RIR-001 (Low) — Document version baseline for `rorg-v1.md`**
   - Options:
     - **A (Default):** Treat versioning as starting at `1.0.0` on the first authorised correction (record externally; do not edit `rorg-v1.md` yet).
     - **B:** Record that `rorg-v1.md` uses an explicit baseline version `1.0.0` via a separate addendum.

8. **RIR-002 (Low) — Escaped numbered headings (`1\.`) in `rorg-v1.md`**
   - Options:
     - **A (Default):** Accept as-is; make no formatting edit.
     - **B:** Authorise a pure-Markdown normalisation on the next approved document revision.

9. **RIR-011 (Medium) — Meaning of "revoke" for stored Cloudflare credential**
   - Options:
     - **A (Default):** "Revoke" deletes the stored copy in Gitana and directs the user to Cloudflare to invalidate the token; define minimum token permissions in Phase 1.
     - **B:** Request broader Cloudflare API permissions so Gitana can invalidate the token remotely.

10. **RIR-012 (Low) — §4 dependency map formatting in `rorg-v1.md`**
    - Options:
      - **A (Default):** Restore the §4 dependency map layout as an authorised formatting correction (with version/date update and change report) in a dedicated PR.
      - **B:** Defer formatting cleanup and leave `rorg-v1.md` untouched for now.

11. **Agent Classes & Routes §5 (#1–#3) — Draft conventions** (`docs/agent-classes-and-routes.md`)
    - **#1** May a more capable agent use a simpler route (A using B or C)? — **A (Default):** Yes, with the same limits. | **B:** No; enforce class-matched routes only.
    - **#2** Which route serves a cloud Class A agent for Tool Bridge? — **A (Default):** `TB-RELAY-GET` until a header-based relay route exists. | **B:** Mark unsupported until a header-based relay route exists.
    - **#3** Is a platform "connector" a fourth route? — **A (Default):** Treat it as a route, not a class; define it when one is chosen. | **B:** Define a separate connector class now.

End Step 1 by instructing the owner that they can reply concisely—for example:
- `"Accept all defaults"`
- `"Accept all defaults for Part A except D-RORG-04: B; skip Part B"`
- Or list answers individually with any conditions (e.g., `"D-RORG-12: A, max TTL 15 minutes"`).

Do NOT proceed to Step 2 until the owner responds.

---

### Step 2 — Update the registers strictly based on the owner's answers

After the owner responds, apply **only** the answers actually provided (never fill in unanswered optional items):

1. **`modules/rorg/docs/decision-register.md`**
   - For each answered decision (`D-RORG-01`, `D-RORG-02`, `D-RORG-03`, `D-RORG-04`, `D-RORG-12`):
     - In the Summary table, change `Status` from `Open` to `Decided` and record the chosen option/summary (concise). Keep `Blocks` accurate (or change to `—` once unblocked).
     - Under the entry, fill:
       - `**Answer:**` Option letter + owner's exact words or conditions.
       - `**Date:**` Current ISO 8601 date (`YYYY-MM-DD`).
       - Preserve existing notes and append any decision-relevant condition or rationale.
   - Append a dated row to `## History` listing which decision IDs were decided.
   - Do NOT store secrets, tokens, or credentials.

2. **`modules/rorg/docs/issues-register.md`**
   - Do NOT close issues whose closing condition requires Phase 1 contracts, prototypes, or tests that do not yet exist (for example, `RIR-006`, `RIR-007`, `RIR-008`, `RIR-009`, `RIR-011`). Instead, append a dated **Update** line referencing the new owner decision ID and stating what remains to close the issue.
   - If the owner explicitly closes an acceptance-only item whose closing condition is fully met by their answer (such as accepting `RIR-001` or `RIR-002`), set its status to `Accepted` (not `Closed` unless a PR/action is completed as specified in its closing condition), record the date, and append a `## History` entry.
   - If the owner chose a direction on `RIR-006` or `RIR-011`, record the direction under that entry while keeping the issue `Open` until the documented closing condition (tests / Phase 1 contract) is met.

3. **`modules/rorg/docs/addendum-register.md` and `modules/rorg/docs/change-request-register.md`**
   - If all answers match the existing baseline (`A` defaults) and do not alter approved scope/architecture, leave both registers unchanged (or record an informational note only if a new binding rule/condition was added by the owner).
   - If any answer departs from `modules/rorg/rorg-v1.md` or creates a binding condition (e.g., choosing GitHub App installation tokens under `RIR-006: B`, or setting a binding constraint on `D-RORG-12` / `D-RORG-03` / `D-RORG-04`), create the next sequential `CR-RORG-nnn` and/or `ADD-RORG-nnn` entry marked `Approved` (citing the owner's answer and date), describe the affected sections, and append a `## History` row to each modified register.
   - Do NOT modify `modules/rorg/rorg-v1.md` itself.

4. **`docs/agent-classes-and-routes.md`**
   - If `D-RORG-12` is answered, update Open point #4 in §5 to link the decided `D-RORG-12` outcome (still do not claim routes are built or tested).
   - If the owner answered Part B #11 (open points #1–#3), update those rows in §5 with the owner's answers and date.

5. **`modules/rorg/docs/plan-completion-register.md`**
   - Do NOT mark any phase, deliverable, or release gate `Done` or `In progress` merely because decisions were closed. Only the owner sets `Done` with merged PR/test evidence.

6. **Handling `RIR-012` (only if the owner explicitly picked `A`):**
   - Remember that this prompt's default rule is not to edit `rorg-v1.md`. If the owner explicitly approves correcting the §4 dependency map layout (`RIR-012: A`), either confirm whether to apply it in a separate PR or—if applying it directly—follow every requirement in `rorg-v1.md`'s Change Control section (version code, ISO 8601 date, change description, and mandatory report).

---

### Step 3 — Verify and report back concisely

Before responding:
- Confirm all edited Markdown tables remain well-formed and IDs/links match existing conventions.
- Confirm `modules/rorg/rorg-v1.md` was NOT modified (unless explicitly authorised for `RIR-012` formatting).
- Confirm no fake approvals, test results, PR references, or dates were introduced.
- Confirm zero secrets appear in any file.

Return a concise summary reporting:
- Decisions changed from `Open` to `Decided` (ID, chosen option, date).
- Any items left `Open` or unanswered.
- Which register files were updated (and whether any new `CR-RORG-nnn` / `ADD-RORG-nnn` entries were added).
- Whether `modules/rorg/rorg-v1.md` remained unchanged (per change-control rules).
- Remaining High-severity blockers before coding (e.g., `RIR-006`, `RIR-007`, `RIR-009`) and the immediate next step (drafting the five Phase 1 specification deliverables).
```

---

## Quick Reference — Current Open Decisions Snapshot (2026-12-25)

| ID | Decision | Proposed Default (A) | Blocks |
|---|---|---|---|
| `D-RORG-01` | Phase 1 contracts binding before Phases 2–9 | Yes — finish Phase 1 first | Phase 2+ |
| `D-RORG-02` | Fine-grained read-only PATs only | Yes — reject classic PATs | Phase 2, 5 |
| `D-RORG-03` | Snapshot delivery for Class C agents in v1 | Yes — required in v1 | Phase 8 |
| `D-RORG-04` | Multiple concurrent user-owned gateways | Yes — explicit per-task selection | Phase 6, 7 |
| `D-RORG-12` | Class B link delivery in ordinary chat | Yes, narrowly — pinned, revocable, short-lived | Phase 8 |
