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
