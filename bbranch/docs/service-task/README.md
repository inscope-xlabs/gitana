# Service Task: Plan-Driven Build Branch Execution

This directory contains the supporting artifacts for a reusable **Build Branch service task** that executes the RORG access implementation plan (and similar multi-phase plans) through repeated, register-driven agent runs.

## Purpose

An operator creates the same abstract handoff repeatedly. Each agent invocation:

1. Loads the binding plan and live registers.
2. Performs a bounded verification of recent stages.
3. Scans a limited frontier of candidate items.
4. Selects the highest-priority non-blocking item compatible with the selected delivery mode.
5. Claims the item, executes it, delivers according to the mode, and updates the registers.

The original source plan is consulted only when the binding itself is revised. Durable state lives in the registers.

## Contents

| File | Role |
|------|------|
| `binding-plan.md` | Thin translation of the source RORG access plan into Build Branch terms (items, dependencies, delivery modes, register obligations, exit tests). |
| `assignment-algorithm.md` | Set-agnostic selection rules, verification window, frontier scan, claim protocol, and blockage handling. |
| `completion-register.md` | Schema and initial content for tracking item status, claims, evidence, and blockers. |
| `abstract-handoff-prompt.md` | Reusable prompt text for the Build Branch handoff package. |
| `task-report-template.md` | Short structured report the agent must produce with every delivery. |

## How to use

1. Review and accept (or edit) the binding plan and algorithm.
2. Seed the completion register from the binding plan’s item list.
3. Create a Build Branch task whose handoff package includes:
   - this directory’s files (or the subset required),
   - the chosen delivery mode for the agent class,
   - any additional live registers.
4. After each successful review and merge, re-issue the identical handoff. The registers advance the frontier automatically.
5. Close a phase only when its exit tests (listed in the binding plan) pass and the operator approves.

## Design principles

- One reviewable change per task.
- Registers are the progressive memory; the binding plan is the stable contract.
- Delivery mode is selected by the operator according to agent capabilities (Class C / B / A).
- Blockages are recorded cleanly; agents must not invent workarounds.
- Bounded scan (verification of recent N stages + frontier of M candidates) minimises re-parsing and drift.

## Related source

- Source plan: `bbranch/docs/class-alignment/RORG access implementation plan.md`
- Coding Standards: `docs/Coding Standards.md`
- Existing RORG registers under `modules/rorg/docs/`

## Status

Initial sample set for review. Not yet authorised for production use.
