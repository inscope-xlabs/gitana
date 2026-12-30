# Assignment Algorithm (Set-Agnostic)

**Status:** Sample for review  
**Purpose:** Allow any compatible agent to select the next executable item without re-parsing the entire source plan on every run.

## Parameters (declare in binding plan or task)

| Parameter | Suggested default | Meaning |
|-----------|-------------------|---------|
| N | 3–5 | Number of most recent completed / in-progress items that must be re-verified |
| M | 5–8 | Size of the frontier the agent may examine |
| Claim TTL | 4 h (configurable) | After this a claim is considered stale and may be taken by another run |
| Delivery mode | set at task creation | Filters the candidate set |

## Algorithm

### 1. Load durable state
Read the completion register (and any claim ledger or blocked list). This is the sole source of truth for status.

### 2. Bounded verification (window of N)
For the N most recent items that are marked Done or In progress:

- Confirm the recorded status is still accurate.
- Confirm dependency edges that were previously satisfied remain satisfied.
- Confirm no new blocker has appeared that should reopen the item.
- If any discrepancy is found, record it and stop (or surface it as a new issue). Do not proceed to selection.

This step minimises drift and closed loopholes without a full plan walk.

### 3. Frontier scan (next M candidates)
Starting from the earliest item that is not Done:

- Examine up to M candidates in plan order (or priority order if the binding plan defines weights).
- For each candidate compute:
  - Dependency readiness (all predecessors Done or explicitly waived).
  - Current status (Not started, Blocked, In progress, Done, \ldots).
  - Compatibility with the delivery mode of *this* task execution.
  - Whether a live (non-stale) claim already exists.

### 4. Selection rule
Select the single highest-priority candidate that is:

- dependency-ready,
- not Blocked,
- not covered by a live claim,
- executable under the current delivery mode.

If several candidates satisfy the filters, prefer:

1. the earliest in plan order, or
2. the one that unblocks the largest number of downstream items, or
3. any item explicitly marked as a phase-exit gate.

If no candidate qualifies, the agent records “no executable item under current mode / state” and stops cleanly.

### 5. Claim
Before any work:

- Write an atomic claim into the completion register (or claim ledger):  
  `timestamp`, `run-id` or agent identity, `item-id`, `delivery-mode`, short note.
- Treat an existing non-stale claim as a hard lock.
- If the write fails (concurrent claim), back off and re-evaluate.

### 6. Execute
Perform only the claimed item (or the smallest reviewable slice that advances it).  
Follow Coding Standards C → B → A.  
Produce delivery in the selected mode.

### 7. Update & report
- Transition the item status (In progress → Done / Blocked / Needs decision, etc.).
- Attach evidence (commit SHAs, test results, file list).
- Update any decision or issues registers that were touched.
- Emit a filled task report.
- Clear or expire the claim.

### 8. Blockage handling
A blockage is a blockage. The agent must:

- leave the item in a clean Blocked (or Needs decision) state,
- record a precise reason and pointer to the missing decision or external dependency,
- and stop.

It must not invent workarounds, skip items, or silently widen scope.

## Concurrency & safety notes

- Claims are the primary mutual-exclusion mechanism.
- Registers should be updated with clear, reviewable diffs so concurrent human review remains possible.
- The algorithm is deliberately conservative: when in doubt, leave the item untouched and surface the ambiguity.

## Tuning

N and M can be raised for deeper audits or lowered for very frequent, low-latency runs. The binding plan should record the values that were used for any given phase.
