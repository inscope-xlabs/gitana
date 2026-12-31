# Abstract Handoff Prompt — Plan-Driven Service Task

**Status:** Sample for review  
**Intended use:** Paste (or reference) this text as the core of a Build Branch handoff package. The operator adds the selected delivery mode and any extra live registers.

---

You are executing a Build Branch **service task** against the RORG access implementation plan.

### Authoritative documents (read these first)
- `binding-plan.md` — the stable contract (items, dependencies, allowed modes, register obligations, exit tests).
- `assignment-algorithm.md` — the selection, verification and claim rules you must follow.
- `completion-register.md` (or its live counterpart) — the progressive memory.
- Any additional decision / issues registers supplied in this handoff package.

The original source plan is background only. Do not re-parse it unless the binding plan itself is being revised.

### Your procedure
1. Load the registers and binding plan.
2. Perform the bounded verification window (N most recent items).
3. Scan the frontier (next M candidates).
4. Select the single highest-priority item that is dependency-ready, unblocked, unclaimed, and compatible with the **delivery mode declared for this task**.
5. Write a claim before any work begins.
6. Execute only that item (or the smallest reviewable slice that advances it). Follow Coding Standards C → B → A. Search the repository for existing references before editing.
7. Produce delivery strictly in the declared mode.
8. Update the completion register (status, evidence, clear claim) and any other registers you touched.
9. Emit a filled task report using the supplied template.

### Hard constraints
- One reviewable change only.
- A blockage is a blockage: leave the item cleanly Blocked / Needs decision with a precise reason and stop. Do not invent workarounds or skip items.
- Do not alter the binding plan or the algorithm unless this task was explicitly opened for that purpose.
- Respect the delivery-mode matrix; refuse work that the current mode cannot support.

### Delivery mode for this run
<!-- Operator fills this at task creation -->
`{{DELIVERY_MODE}}`   (e.g. diff/text | git_push session | surface_link_v3 | \ldots)

### Success
The task is complete when the claimed item has a clean status transition, the required registers are updated, the task report is present, and the delivery artifact is ready for operator review.

---

End of abstract prompt.
