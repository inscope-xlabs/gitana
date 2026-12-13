# Build Branch unified pilot (v2)

Planning and tracking documents for unifying the three Build Branch flows (original proof of concept, guided setup,
v3.1 trusted workflow) into one task model, lifecycle, store and operator interface.

> **State on 13 December 2026:** the specification is *proposed*. Decisions D-01 to D-07 are recorded, Phase 0, Phase 1
> and P2.1 (plus P2.2–P2.4 per register) are authorised, and Phase 1 is implemented. P0.4 is done; P0.5 and P2.1 are in review;
> P0.2 and P0.3 are not started. The [completion register](plan-completion-register.md) holds the current status.

**This is the only implementation pathway for Build Branch.** Earlier plans are closed
([plan-closure.md](plan-closure.md), D-08). Specifications and registers are kept.

## Documents

| Document | What it holds | Changes when |
|---|---|---|
| [Specification v2](unified-build-branch-pilot-architecture-specification-v2.md) | Architecture and requirements | Only through an approved addendum or a new version |
| [Implementation plan](implementation-plan.md) | Phases, work packages, files, tests, requirement coverage | Work is re-sequenced or re-scoped |
| [Plan completion register](plan-completion-register.md) | Status and evidence of every work package and acceptance criterion | Work starts, finishes or is verified |
| [Decision register](decision-register.md) | Owner decisions D-01 onwards | The owner decides |
| [Contract mapping](design/contract-mapping.md) | BTC 1.3, the `TaskContract` mapping and legacy rules (P0.4) | The contract design changes |
| [Migration inventory](design/migration-inventory.md) | Every `:bbranch` on-device store, path, format, writer and `ADD-002` journal classification (P0.5) | On-device storage changes before migration |
| [Issues register](issues-register.md) | Defects, deviations, gaps and risks | Something is found or closed |
| [Addendum register](addendum-register.md) | Corrections and changes to the specification | The specification is found wrong or must change |
| [Plan closure](plan-closure.md) | Which earlier documents are closed or kept, and where their open items went | An earlier document's standing changes |
| [AGENTS.md](AGENTS.md) | Rules for agents working on the pilot | Working rules change |

## Start here

1. Read the specification, §1 to §7 first.
2. Read the recorded decisions in the [decision register](decision-register.md).
3. Read the approved addenda in the [addendum register](addendum-register.md).
4. Check authorisation and status in the [completion register](plan-completion-register.md).

**Next step:** review P0.5 and P2.1, and complete the remaining Phase 0 documents (P0.2, P0.3). Phase 2 packages P2.2–P2.6 wait on P0.5 owner acceptance.

## Related documents

- [`docs/build-branch/`](../../../docs/build-branch/): functional specification v3, the v3.1 addendum, and closed plans
- [`docs/Coding Standards.md`](../../../docs/Coding%20Standards.md)
- [`docs/xgn/`](../../../docs/xgn/): authoritative for agent ingress
- [`bbranch/README.md`](../../README.md) and [`bbranch/docs/integration/`](../integration/)

The registers in `docs/x31/` belong to the Tool Bridge plan, not to this pilot.
