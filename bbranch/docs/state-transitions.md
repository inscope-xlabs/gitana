# Build Branch — the state model of a task

The state of a task is kept in **three dimensions**, because the specification forbids
collapsing the whole workflow into one status field (spec v3, section 7.1). The table below
is the formal deliverable of the addendum (stage 5) and it is the same table that the
module enforces: `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/state/TaskStates.kt`
holds it as data, and the unit test walks it.

---

## 1. The three dimensions

| Dimension | What it describes |
|---|---|
| **Execution** | where the work of the agent stands |
| **Delivery** | where the files of the agent stand |
| **Repository** | where the branch of the task stands |

## 2. The execution

| From | To |
|---|---|
| `PENDING` | `PROVISIONING` |
| `PROVISIONING` | `READY` |
| `PROVISIONING` | `FAILED` |
| `READY` | `SUBMITTED` |
| `READY` | `CANCEL_REQUESTED` |
| `SUBMITTED` | `ACCEPTED` |
| `SUBMITTED` | `CANCEL_REQUESTED` |
| `SUBMITTED` | `RECOVERY_REQUIRED` |
| `ACCEPTED` | `RUNNING` |
| `ACCEPTED` | `CANCEL_REQUESTED` |
| `RUNNING` | `COMPLETION_REPORTED` |
| `RUNNING` | `CANCEL_REQUESTED` |
| `RUNNING` | `TIMED_OUT` |
| `RUNNING` | `RECOVERY_REQUIRED` |
| `CANCEL_REQUESTED` | `CANCELLED` |
| `COMPLETION_REPORTED` | `VALIDATING` |
| `VALIDATING` | `COMPLETED` |
| `VALIDATING` | `FAILED` |

The time limit of the task is **reported**, not enforced (spec v3, section 11.7).

## 3. The delivery

| From | To |
|---|---|
| `PENDING` | `PREPARING` |
| `PREPARING` | `SUBMITTED` |
| `SUBMITTED` | `CHECKS_PASSED` |
| `SUBMITTED` | `CHECKS_FAILED` |
| `SUBMITTED` | `REJECTED` |
| `CHECKS_PASSED` | `DELIVERED` |

The states `awaiting_checks` and `awaiting_review` belong to the pull request mode and
are reserved.

## 4. The repository

| From | To |
|---|---|
| `ABSENT` | `BRANCH_CREATED` |
| `BRANCH_CREATED` | `BRANCH_UPDATED` |
| `BRANCH_UPDATED` | `BRANCH_DELETED` |
| `BRANCH_CREATED` | `REPOSITORY_ERROR` |
| `BRANCH_UPDATED` | `REPOSITORY_ERROR` |

## 5. Reported and verified

A fact that was only **reported** is not a fact. The rules of the module are:

- the state of the execution moves to `COMPLETION_REPORTED` when the agent says that it
  is done, and only to `COMPLETED` after the delivery was checked, the archive was
  verified and the operator confirmed the success criteria;
- the branch is only `BRANCH_DELETED` after the provider confirmed that the reference is
  gone;
- the files are only `DELIVERED` after they were written and read back;
- the collection is only offered when the archive was verified against its manifest.

The screen shows the three positions apart, so that a task that is running while its
delivery has not arrived yet does not look like a finished task.
