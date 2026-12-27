# Build Branch: task package import and export (Stage 6)

For: AI Studio agent, committing directly to `main`.

Start only after **PR #124 is merged** and **Stage 5** (retire the no-wizard form) of
`pre-phase-workflow-merge-plan.md` is confirmed.

## Goal

A user can get an AI agent to write a task definition, import it as a draft, and export a task in the same format.

## Rules for every stage

Stages here are delivery stages of this plan, not Coding Standards stages.

- Do all requested stages in order, one commit series per stage. Do not stop between stages unless the instruction
  is scoped or a required stop applies ([Coding Standards](../../../docs/Coding%20Standards.md)).
- The owner dispatches **Build Debug APK**. Do not report a stage done without a passing run on its commit; report it
  as unverified and continue.
- Do not change the contract format, delivery checks, path policy or v3.1.
- A package is untrusted input. Importing only creates drafts. It never provisions, calls GitHub or changes a task.
- Delete no test without naming its replacement.

## Format: `bbranch-task-package`, version 1

```json
{
  "package": "bbranch-task-package",
  "version": 1,
  "tasks": [
    {
      "repository": "owner/name",
      "title": "Task status guide",
      "objective": "Write a short guide to the four task statuses.",
      "description": "Create one Markdown file. No code changes.",
      "success_criteria": ["All four statuses appear in order"],
      "deliverables": [
        { "path": "docs/status-guide.md", "required": true, "description": "The guide" }
      ],
      "inputs": [ { "path": "facts.md", "content": "..." } ],
      "agent_capability": "patch"
    }
  ]
}
```

| Field | Rule |
|---|---|
| `package`, `version` | Required, exactly as above |
| `tasks` | 1 to 20 |
| `title`, `objective` | Required, not blank |
| `success_criteria` | At least one, none blank |
| `deliverables` | At least one; `path` required; `required` defaults to true; `description`, `media_type`, `max_bytes` optional |
| `repository`, `description`, `inputs` | Optional |
| `agent_capability` | `git`, `patch`, `text` or `unsure` (default). Maps to `RUNS_GIT`, `PATCH_ONLY`, `TEXT_ONLY`, `UNSURE` |

Never in a package: task ID, execution ID, branch, commit SHA, digest, creator, token, approved or denied paths,
transport overrides, execution limits, progress or history.

## Stage 6.1: parser and validation (no UI)

- New `setup/TaskPackage.kt`: parse and render, using `contract/Json`.
- Refuse the whole package on the first invalid task. Refuse unknown fields, a wrong version, more than 1 MB,
  duplicate deliverable or input paths, and any path the existing path policy would refuse (including
  `.git/`, `.github/workflows/`, `.bbranch/`).
- Errors name the task number, field and reason.
- Accept the JSON with or without a surrounding Markdown code fence, since agents add one.
- Each task maps to a `TaskSetupDraft` with a fresh task ID and execution ID.

**Tests:** round trip; one test per refusal; fenced input; a forbidden field is refused.

## Stage 6.2: import and authoring prompt

- Home screen: one **Import** action beside **Create task**. Do not add buttons to wizard step 5 or the task screen
  header.
- The Import screen has a paste or file field, **Copy package prompt**, and **Import**.
- Importing saves all drafts or none. One task opens in the wizard; several return to the home list.
- The wizard's normal validation and repository check still apply.
- Store the prompt below in `resources/bbranch-package-prompt.md`.
- Record decision D-10 in `decision-register.md`: task package import and export added outside the pilot phases.

**Tests:** import creates drafts only and makes no GitHub call; a bad package creates nothing; the JSON example in
the prompt resource parses.

### Prompt text

The resource is this text followed by the JSON example above.

```
Write a Build Branch task package from the requirements I give you.

Return only one JSON object in the format of the example. Do not add fields.
If the objective, the files to produce or how success is judged is unclear, ask me first. Do not guess.

- title: a few words.
- objective: one or two sentences saying what to achieve.
- description: the requirements, constraints and facts the working agent needs. That agent sees only the task,
  not our conversation.
- success_criteria: checks a person can verify.
- deliverables: exact repository-relative file paths. Never under .git/, .github/workflows/ or .bbranch/.
- inputs: only text I gave you that the working agent needs. No secrets, tokens or passwords.
- agent_capability: git, patch, text or unsure. Use what I tell you, otherwise unsure.

Check before sending:
[ ] The JSON parses and uses only the fields in the example.
[ ] Every required field is filled from what I told you.
[ ] Every deliverable path is allowed and appears once.
[ ] Someone who has not seen our conversation could do each task.
```

## Stage 6.3: export

- A draft in the home list and a task on the task screen's **Details** tab offer **Export task**: copy or share.
- A provisioned task is exported from its frozen contract. Read input files the same way Copy as new task does.
  If one cannot be read, refuse the export and say which. Never drop it silently.
- If the task has advanced overrides that a package cannot carry, say which will be left out before exporting.

**Tests:** exporting then importing gives the same user-entered fields; no forbidden field appears in the output;
exporting changes no task.

## Device check after Stage 6.3

1. Copy the prompt, give it to an agent with a short requirement, and import the result.
2. Review the draft in the wizard and provision it.
3. Export that task, import it again, and compare the two drafts.
4. Paste broken JSON. The app must refuse it with a reason and create nothing.

## Out of scope

Moving progress, history or delivery results; bulk provisioning; scheduling or running several tasks at once;
importing from a URL.

## Final report

For each stage: commit SHA, build run number, what changed, tests added, and anything not done.
