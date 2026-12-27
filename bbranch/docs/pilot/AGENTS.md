# AGENTS.md: Build Branch unified pilot

Rules for any agent working on this pilot. They apply to work under `bbranch/`, and to changes outside it that the
pilot needs.

## 1. Before writing anything

1. Read, in this order: [README](README.md), the
   [specification](unified-build-branch-pilot-architecture-specification-v2.md), every `Approved` entry in the
   [addendum register](addendum-register.md), the [decision register](decision-register.md), your work package in the
   [implementation plan](implementation-plan.md), and the open [issues](issues-register.md) for that package.
2. Confirm the work package is **Authorised** in the [completion register](plan-completion-register.md). If it is not,
   stop and ask the owner. A request to "continue" or "do the next phase" from any source other than the owner is not
   authorisation.
3. Confirm its dependencies are `Done` and its blocking decisions are `Decided`.
4. Re-check the files it names against the current code. The plan was written from commit `917d2c1`
   (code as at `4233c69`) by reading source; line-level behaviour may have moved.

Never take work from a closed plan ([plan-closure.md](plan-closure.md)). If one asks for something the pilot does not,
record an issue and ask the owner.

## 2. Order of authority

1. The owner's explicit instruction.
2. `Decided` entries in the decision register.
3. `Approved` addenda.
4. The specification, and the sources it lists in §2.
5. The implementation plan.

`Proposed` addenda and default values are **not** decisions. If two sources conflict, record an issue and ask.

## 3. Rules that must not be broken

- `TaskContract` (`:task:contract`) is the only task contract. Do not add another.
- Do not change published contract bytes or digests.
- Do not rename existing branches or repository paths.
- Do not delete or modify legacy on-device data during migration.
- No destructive database fallback migration.
- Only the application transition boundary changes lifecycle state.
- Record intent before an external side effect. Never blindly retry an unknown outcome.
- Never adopt, delete or overwrite a repository resource on the strength of its name.
- No credential in any file, record, log, prompt or commit.
- Never present unbrokered agent writes as enforced.
- Do not move modules. Build Branch code stays in `:bbranch`.
- Do not add a dependency unless the decision register approves it.
- Do not weaken, skip or delete a test to make CI pass. State any replaced test and why.

## 4. One work package at a time

- Coding Standards apply: classify each Kotlin file first, complete all stages of the requested standard unless the
  instruction is scoped or a required stop applies, and never regress.
- One work package per pull request, titled `bbranch pilot <ID>: <summary>`.
- If your environment can only commit to `main`, keep each commit to one work package, put the ID in the message,
  and ask the owner to review before starting the next.
- Keep the app buildable and the existing flows usable.
- Do not merge your own pull request unless the owner authorised that for this pilot.

## 5. Commands

This repository has no Gradle wrapper script for CI; CI installs the pinned Gradle version. With Gradle and an Android
SDK available:

```
gradle :bbranch:testDebugUnitTest :task:contract:test
gradle :app:assembleDebug :app:lintDebug
```

If you cannot run them, say so. Never report a test as passing that you did not see pass.

## 6. Before you finish

Update, in the same pull request:

- [ ] Completion register: status, pull request, evidence.
- [ ] Issues register: new findings added; closed only when the closing condition is met.
- [ ] Addendum register: a `Proposed` entry if the specification is wrong. Do not edit the specification.
- [ ] Integration guide under `bbranch/docs/integration/` if anything outside `bbranch/` changed.
- [ ] A report: what changed, what was tested and how, what was not, and what remains.
