# Completion Register — RORG Access Service Task

**Status:** Sample schema + seed  
**Binding plan:** `binding-plan.md`  
**Last updated:** 2026-12-30 (seed)

This register is the progressive memory for the service task. Every agent run must read it and, on success or clean blockage, update it.

## Schema (per item)

| Field | Type | Description |
|-------|------|-------------|
| id | string | Item identifier (e.g. 1.1, 2.4) |
| title | string | Short work summary |
| status | enum | `Not started` \| `In progress` \| `In review` \| `Done` \| `Blocked` \| `Needs decision` |
| depends_on | list | Item ids that must be Done |
| claim | object or null | `{ timestamp, run_id, delivery_mode, note }` — present only while claimed |
| evidence | list | Commit SHAs, PR links, test result summaries, file paths |
| blocker | string or null | Precise reason when status is Blocked / Needs decision |
| updated | ISO date | Last status change |
| notes | string | Free-form residual risk or operator comment |

## Seed (Phase 1)

| id  | title | status | depends_on | claim | evidence | blocker | updated | notes |
|-----|-------|--------|------------|-------|----------|---------|---------|-------|
| 1.1 | Inventory creation / handoff / intake paths; record decisions | Not started | — | — | — | — | 2026-12-30 | |
| 1.2 | Method registry + class table | Not started | 1.1 | — | — | — | 2026-12-30 | |
| 1.3 | Contract version, legacy mapping, export/import | Not started | 1.2 | — | — | — | 2026-12-30 | |
| 1.4 | Method selection by level; class at handoff | Not started | 1.2 | — | — | — | 2026-12-30 | |
| 1.5 | Access profile store, default gateway, read scope | Not started | 1.1 | — | — | — | 2026-12-30 | |
| 1.6 | Numbered handoff folder, index tiers, short message, prior patches | Not started | 1.4, 1.5 | — | — | — | 2026-12-30 | |
| 1.7 | Class-based handoff, paste selection, numbered parts, direct access | Not started | 1.6 | — | — | — | 2026-12-30 | |
| 1.8 | Diff & text adapters → candidate-delivery record | Not started | 1.3 | — | — | — | 2026-12-30 | |
| 1.9 | Persist method/class/evidence/outcome; revoke on state change | Not started | 1.8 | — | — | — | 2026-12-30 | |

## Phase 2 & 3

Items will be appended (or a separate section opened) once Phase 1 exit tests pass and the operator authorises the next phase. Until then they remain outside the selectable frontier.

## Claim protocol (reminder)

1. Before work, write a claim object.
2. On completion or clean stop, clear the claim and set the new status + evidence / blocker.
3. Stale claims (older than Claim TTL) may be overwritten after a verification note is added.

## Update discipline

- Prefer small, reviewable diffs.
- Never delete history; append notes or move previous evidence into an archive section if the register grows large.
- The agent that claims an item is responsible for the subsequent status transition.
