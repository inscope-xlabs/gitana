# Fix verification

**Task id:** task-q0mdeq2rvx

**Execution id:** exec-0b786amhin

**Contract digest:** d16d85d960a2544cfd14a5211fffca28773f8601bf63929ace745095cf491323

**Read first:** `AGENTS.md`, in the same folder as this file.

## Objective

Create two new Markdown files with the exact content given in the task description.

## Description

This is a test of the Build Branch app. No code changes are needed.

Create these two files. Copy the content exactly, adding nothing.

File 1: bbranch-test/fixes/summary.md

# Fix verification

This task checks the fixes found during the first device test.

File 2: bbranch-test/fixes/checklist.md

# Checklist

- The handoff names the patch base and the source commit.
- A pasted delivery was still there after a force-stop.
- The branch check reported what was pushed.

Do not create, change or delete any other file.

## Files to deliver

| Path | Type | Required | Validator | Limit |
|---|---|---|---|---|
| `bbranch-test/fixes/summary.md` | text/markdown | yes | markdown-basic | 131072 |
| `bbranch-test/fixes/checklist.md` | text/markdown | yes | markdown-basic | 131072 |

## Success criteria

- Both files exist under bbranch-test/fixes/

## Rules

- Write only the files that are listed above, at exactly these paths.
- Add no other file and rename nothing.
- You may not: merge, bypass_checks, change_policy.
- You may not write into: .git/, .github/workflows/, .bbranch/.
- The contract digest above identifies the contract. Quote it when you hand the files in.
