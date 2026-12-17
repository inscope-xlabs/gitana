# Task status guide

**Task id:** task-t6kcud5on0

**Execution id:** exec-zsaci9lcte

**Contract digest:** 6d5dbb464a6666afec7453d1c7bc39e1118fbf885d527aa4f165399a2ab1d176

**Read first:** `AGENTS.md`, in the same folder as this file.

## Objective

Write a short guide explaining the four Build Branch task statuses.

## Description

Create one new Markdown file: bbranch-test/status-guide.md. No code changes are needed.

The reader uses the Build Branch app but is not a programmer.

The file must contain, in this order:
1. The heading "Task status guide".
2. One sentence saying what the guide is for.
3. A table with the columns "Status", "What it means" and "What to do next", with one row for each status below.

Use these facts and do not add others:
- Draft: the task is still being set up. Next: finish the wizard and provision it.
- Provisioned: the task branch and task files exist. Next: copy the handoff to an agent.
- Submitted: the handoff was copied or a delivery was entered. Next: check the delivery, then commit it.
- Committed: the delivery is on the task branch. Next: collect the files.

Keep the file under 20 lines. Do not create, change or delete any other file.

## Files to deliver

| Path | Type | Required | Validator | Limit |
|---|---|---|---|---|
| `bbranch-test/status-guide.md` | text/markdown | yes | markdown-basic | 131072 |

## Success criteria

- The guide explains all four statuses in order, one table row each

## Rules

- Write only the files that are listed above, at exactly these paths.
- Add no other file and rename nothing.
- You may not: merge, bypass_checks, change_policy.
- You may not write into: .git/, .github/workflows/, .bbranch/.
- The contract digest above identifies the contract. Quote it when you hand the files in.
