# Open PR: what the agent does

## 1. Class A (shell and git)

1. Check out this task's branch.
2. Check the configuration without pushing:

   ```bash
   python3 service-tasks/open-pr/open_pr.py --dry-run \
     --config .bbranch/tasks/<this task id>/inputs/run-config.md \
     --report service-tasks/pr-runs/report.md
   ```

3. If it prints `DRY_RUN` or `NOTHING_TO_PROMOTE`, run the same command without `--dry-run`.
4. Deliver `service-tasks/pr-runs/report.md` by the transport in your handoff. Deliver it for every outcome.

Opening the pull request uses `GITHUB_TOKEN` or `GH_TOKEN` (write access to contents and pull requests).
Without one the script still pushes the branch and puts a link in the report.

## 2. When it stops

The status starts with `BLOCKED_` and the report names the next step. You may run the script again after
`NETWORK`, `PUSH_REJECTED` or `GIT_FAILED`. For every other status, report it and stop.
Never edit `run-config.md`, change `validated_head`, add exclusions, resolve conflicts or push by hand.
Those are the operator's decisions.

## 3. Class B (web links) and class C (text only)

You cannot push, so you cannot open the pull request. Do not claim to have done it. Deliver the report with
status `BLOCKED_AGENT_CLASS`, say what you could check (class B may open the repository access link or
GitHub pages), and ask the operator to give this task to a class A agent.
