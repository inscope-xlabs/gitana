# E4 Enhancement — Reconcile O5/O6 "draft / awaiting approval" language

**Target file:** `docs/x31/merged-plan.md`
**Plan reference:** §9 "Deficiencies" item 8; §4.1 of the parent remediation
plan.
**This is a documentation-only change.** It does NOT modify any source file,
test file, or schema.

**Delivery:** standalone PR (not bundled with the E4 test PRs). This keeps
the diff reviewable in isolation and unblocks both E3 and E4.

## What the plan says

Parent remediation plan §4.1:

> The merged plan says O5 (`nav_command` / `nav_reply` payload fields) and O6
> (per-message MAC) were approved on 29 November 2026. Some E3/E4 text still
> calls them drafts or says approval is pending. Reconcile stale wording
> against the signed decision record and exact approved contract before
> changing code.

Plan §18 item 2:

> Reconcile E3/E4 statements that O5/O6 remain drafts/awaiting approval with
> the owner-decision section stating they were approved on 29 November 2026.
> The signed record is authoritative.

## Required work

1. **Locate the decision record.** Find the signed owner-decision entry that
   approved O5 and O6 on 29 November 2026. Capture:
   - exact file path
   - anchor/section heading
   - exact wording of the approval
2. **Enumerate stale references.** Search `merged-plan.md` for every line
   that says, in any form:
   - "O5 is a draft"
   - "O5 pending approval"
   - "O5 approval required before …"
   - "O6 is a draft"
   - "O6 pending approval"
   - "per-message MAC is not yet approved"
   - any equivalent hedge language around O5/O6
3. **Enumerate silent references.** Search for lines that describe O5/O6
   behaviour *as if* their shape were still negotiable — e.g., "O5 fields
   will be decided in Phase E3" or "O6 format TBD".
4. **Draft replacement wording.** For each stale reference, propose replacement
   text that:
   - states O5/O6 are APPROVED
   - cites the decision record (file + date) inline
   - preserves whatever E3/E4 implementable detail followed the original
     wording
5. **Do NOT change E3/E4 implementation directives.** This is a wording
   change, not a scope change. If a stale phrase is entangled with a directive
   (e.g., "when O5 is approved, implement X"), the replacement should read
   "per approved O5 (29 Nov 2026), implement X".
6. **Do NOT modify the decision record itself.** It is the source of truth.
   Only `merged-plan.md` is edited.

## Proposed edit locations

*(To be populated after discovery task D-E4-7 is closed. Do not guess at line
numbers — record actual line numbers from the baseline commit.)*

| Line | Current text | Replacement |
|---|---|---|
| TBD | TBD | TBD |

## Acceptance

- [ ] Every O5/O6 stale reference in `merged-plan.md` replaced with approved
      wording citing the decision record
- [ ] Diff contains **only** wording changes (no reorganisation, no scope
      change, no reflowing of unrelated paragraphs)
- [ ] Parent remediation plan §4.1 remains consistent with the change (this
      doc does not modify the parent plan; the parent plan already reflects
      the approved state)
- [ ] PR description links the decision record and lists every line changed
- [ ] No test files changed
- [ ] No source files changed

## Non-goals

- Reconciling E3/E4 implementation status (`STANDARD_1_IMPLEMENTED — ACCEPTANCE_PENDING`)
  is out of scope. That is a status-vocabulary change, tracked separately in
  the parent plan.
- Reconciling E9's `NOT_STARTED` vs "Standard 1 implemented" inconsistency
  is out of scope (parent plan §18 item 9).
- Any field-level refinement of O5/O6 payload schema is out of scope — only
  the approval status wording is corrected.