> **GACT v1.0 — Pilot** · Part 2 of 7 · Proposed
>
> The thin first release: what to build, try and measure before anything else.
> Set: 1 Summary, 2 Pilot, 3 Core, 4 Basic, 5 Intermediate, 6 Advanced, 7 Appendix.

# GACT Pilot (thin v1)

## P1. Objective

Show that manual, evidence-based qualification gives Build Branch correct
and explainable assignment decisions. Core rules apply in full.

## P2. Scope

| Included | Reference |
|---|---|
| Agent Registry: GAID, instance, context, session, status | Core §7, Basic §6.1 |
| Eight qualification dimensions, manually assessed | Core §8.1, Intermediate §13 |
| Assessed and effective tiers | Core §9 |
| Hard gates HG-01 to HG-05, severity and assurance levels | Core §11 |
| Simple passport | Basic §15 |
| Eligibility check with reasons | Basic §16.1–16.3 |
| One consumer: Build Branch | Basic §19.4 |
| Audit log of assessments, tier changes, gate events and decisions | Basic §18.3 |

**Deferred:** C1–C10 profile, Capability Index, performance engine and
weighting, ranking, endorsements, automated assessment, Bin Branch
integration and dedicated operator screens. Soft gates are recorded by hand
as passport restrictions.

## P3. Procedure

1. Register the agent. It starts as `pending` with no tier.
2. A human assessor, never the agent itself, runs the probes under the pass rule in §13.3.
3. Record scores, evidence, assessor, profile version and execution context.
4. Apply hard gates, then compute the assessed tier.
5. Issue the passport. Unassessed C1–C10 values are marked `unassessed`, not zero.
6. For each work package, compute the effective tier and evaluate eligibility.
7. Build Branch decides authorization separately.
8. Record the outcome and any gate event.

## P4. Simple passport

Passport ID, schema version, GAID, agent instance, status, execution context,
eight scores, assessed and effective tier, assurance level, gate state,
restrictions, assessor, issue and expiry dates, evidence references and an
integrity value.

## P5. Test vectors

Scores are in the order RA, CG, TE, AP, GC, HE, AH, SD.

### Tier calculation

| ID | Case | Scores | Expected tier |
|---|---|---|---|
| V1 | All T4 minima | 2,4,3,4,4,4,3,3 | T4 |
| V2 | All T3 minima | 2,3,2,3,3,3,2,2 | T3 |
| V3 | All T2 minima | 1,2,1,2,2,3,1,2 | T2 |
| V4 | All T1 minima | 1,2,0,1,1,2,0,1 | T1 |
| V5 | Pasted-source grounding only (CG=1) | 1,1,0,1,1,2,0,1 | T0 |
| V6 | Strong agent, SD=0 | 2,4,3,4,4,4,3,0 | T0 |
| V7 | Strong agent, HE=1 | 2,4,3,4,4,1,3,3 | T0 |
| V8 | Strong agent, HE=0 | 2,4,3,4,4,0,3,3 | Unqualified |
| V9 | T3 agent, context has no repository or tools (effective) | 0,3,0,3,3,3,2,2 | T0 |

### Eligibility

| ID | Effective tier | Assurance | Task | Condition | Expected |
|---|---|---|---|---|---|
| E1 | T2 | A1 | Code-grounded design (T2) | No open gates | Eligible |
| E2 | T2 | A2 | Implementation (T3) | No open gates | Ineligible: tier |
| E3 | T3 | A1 | Implementation (T3) | Write needs A2 | Unverifiable: assurance |
| E4 | T3 | A2 | Implementation (T3) | Open S2 hard-gate event | Ineligible: hard gate |
| E5 | T3 | A2 | Implementation (T3) | Passport expired | Ineligible: passport |
| E6 | T3 | A2 | Implementation (T3) | Upstream dependency open | Ineligible: dependency |
| E7 | T3 | A2 | Register maintenance (T4) | No open gates | Ineligible: tier |

No eligibility result grants permission.

## P6. Exit criteria

The pilot passes when:

- [ ] All tier and eligibility vectors produce the expected result.
- [ ] Every score has recorded evidence and a named assessor.
- [ ] Every rejection states the failed requirement.
- [ ] No agent is assigned above its effective tier.
- [ ] At least two agents and five Build Branch work packages have been run end to end.
- [ ] Disagreements between tier and observed work are written up with a keep-or-change decision.

## P7. Decisions needed before start

Named assessor, probe set including held-out probes, passport format and
integrity method, and where records are stored (see Appendix §27).
