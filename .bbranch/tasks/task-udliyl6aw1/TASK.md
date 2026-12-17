# Stage 4 update test

**Task id:** task-udliyl6aw1

**Execution id:** exec-qmwggl0p3o

**Contract digest:** 03a49623a255ab69094217286994f45af1df84b1f0331a1042b2472e4c7b669e

**Read first:** `AGENTS.md`, in the same folder as this file.

## Objective

Create one short note with the exact content given in the task description.

## Description

Test task. Create only bbranch-test/stage4.md with exactly this content:

# Stage 4 test

This is version TWO of the note.

## Files to deliver

| Path | Type | Required | Validator | Limit |
|---|---|---|---|---|
| `bbranch-test/stage4.md` | text/markdown | yes | markdown-basic | 131072 |

## Success criteria

- The note matches the task description exactly

## Rules

- Write only the files that are listed above, at exactly these paths.
- Add no other file and rename nothing.
- You may not: merge, bypass_checks, change_policy.
- You may not write into: .git/, .github/workflows/, .bbranch/.
- The contract digest above identifies the contract. Quote it when you hand the files in.
