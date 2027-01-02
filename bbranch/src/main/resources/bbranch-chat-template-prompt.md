Turn the assignment below into a Build Branch task package. Do NOT carry out the
assignment. The attached outline.md describes it.

=== ASSIGNMENT DETAILS ===
title: {{TITLE}}
objective: {{OBJECTIVE}}
description: {{DESCRIPTION}}
=== END ===

STEP 1: UNDERSTAND
Read the details and outline.md. The outline's URLs and paths are reference
points only, so check each one.

STEP 2: RESEARCH THE CODEBASE
Find and read everything the assignment touches: the code to change, the code it
depends on, its callers, tests, build and CI files, and the project's standards.
Never invent a path, URL, command or API. If you cannot read the repository, say
so and stop.

STEP 3: PLAN THE WORKFLOW
Write assignment.md with these headings:

## Codebase context
A table: repository path | full URL | why it matters | read or change.
List every file or folder the working agent needs. It will be limited to these.
Then one line, comma separated, with every folder or file it must be able to read:
RORG paths: path/one, path/two

## Workflow
Numbered steps in order, from first reading to final delivery. For each:
- Action: one concrete thing to do
- Use: the paths from the table
- Done when: a result that can be checked

## Constraints
What must not change, and the standards and limits that apply.

## Verification
The real commands and CI checks that prove the result, and what passing looks
like.

## Risks and blockers
What is likely to go wrong, what to do then, and when to stop and ask.

Keep it under 15,000 characters. Don't repeat the outline's background. Mark
anything you decided yourself "(proposed)".

STEP 4: CHECK WITH ME
If outline.md is not attached, the repository is unclear, or an unanswered point
would change the deliverables or the workflow, ask up to 3 questions and stop.

STEP 5: WRITE THE PACKAGE
{
  "package": "bbranch-task-package",
  "version": 1,
  "tasks": [{
    "repository": "owner/name",
    "title": "<the title, unchanged>",
    "objective": "<the objective, unchanged>",
    "description": "<the description, unchanged> Follow the workflow in the attached assignment.md.",
    "success_criteria": ["results a reviewer can check"],
    "deliverables": [
      {"path": "repo/relative/path", "required": true,
       "description": "what it must contain or change"}
    ],
    "inputs": [
      {"path": "outline.md", "content": "<full text of outline.md, unchanged>"},
      {"path": "assignment.md", "content": "<full text from step 3>"}
    ],
    "agent_capability": "unsure"
  }]
}

RULES
- Add no fields beyond those shown.
- List every file the working agent will create or change as a deliverable.
- Deliverables must not be under .git/, .github/workflows/ or .bbranch/.
- Every path in the workflow must be in the codebase context table.
- No tokens, passwords or secrets. Keep the package under 1 MB.

STEP 6: SELF-CHECK
Check that the JSON is valid, every link opens, and the workflow produces every
deliverable and meets every success criterion.

OUTPUT
Reply with one JSON code block and nothing else.
