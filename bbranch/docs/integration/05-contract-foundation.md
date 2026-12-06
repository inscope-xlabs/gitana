# Integration guide — stage 5 (Build Task Contract 1.1 foundation)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage adds the contract foundation of the addendum. It is **headless**: it changes no
file of the host application, it adds no screen and it asks for no new permission.

The integration of stage 4 still applies unchanged. Nothing in it has to be revisited.

---

## 1. What this stage changes outside `bbranch/`

**Nothing.**

The whole stage lives in the module:

| File | What it does |
|---|---|
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/BuildTaskContract.kt` | The model of BTC 1.1, its canonical serialization and its SHA-256 digest |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/ContractValidator.kt` | The publish-time validation with named, fixable errors |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/PathPolicy.kt` | The canonical handling of the paths (spec v3, section 5.5) |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/ValidatorRegistry.kt` | The seven built-in content validators with pinned versions |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/ContractMigration.kt` | The migration of a task of the base POC into BTC 1.1 |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/MediaTypeInference.kt` | The inference of media type, validator and size cap from an extension |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/contract/Json.kt` | The canonical JSON reader and writer that the digest is computed over |

The host application therefore **does not have to do anything** for this stage. The module
is registered, the screen is built and the graph is wired exactly as in stage 4.

---

## 2. The one behaviour change of the module

The path handling of the base POC is now the single implementation of the module:
`contract/PathPolicy.kt`. The task identity of the base POC
(`task/TaskIdentity.kt`) delegates to it, so that the publish time, the intake of a
delivery and the check of the changes that an agent pushed all judge a path the same way.

Two behaviours of `DefaultTaskIdentityGenerator` stay as they were:

- the file name of the expected output file of the base POC still has to be a **plain file
  name**; a name that contains a separator is refused with *"The file name must not contain
  a path separator."*;
- a path that names a directory is still refused by `rejectionReason`.

The difference is in the separator itself: a backslash is now **normalised** to a forward
slash instead of being refused, and a path that is not in the normalised Unicode form
(NFC) is refused.

The denials of the policy cover a path that is empty, too long, absolute, a parent
traversal, not canonical, in a decomposed Unicode form, percent-encoded, holding a control
character, or holding a drive letter or a stream name. A denied directory denies
everything below it, **wherever** it stands in the path: a file under a nested `.git`
directory is refused like a file under the `.git` directory of the root.

---

## 3. The contract that the module will write in stage 7

This is the shape of the contract that the operator will publish. It is written to
`bbranch/<task-id>` as `contract.json` and it is quoted by the agent, so that the
delivery can be checked against it.

```json
{
  "contract": { "name": "build-task", "version": "1.1" },
  "task": {
    "task_id": "task-8f2c1a90bb",
    "execution_id": "exec-3d91c7e4aa",
    "attempt": 1,
    "title": "Add the greeting service",
    "objective": "The service greets a name and writes a line of plain text.",
    "success_criteria": ["The service greets the name that was given."]
  },
  "repository": {
    "provider": "github",
    "repository": "owner/name",
    "branch": "bbranch/task-8f2c1a90bb",
    "base_revision": "0a1b2c3",
    "template_revision": "bbranch-task-layout/1.1"
  },
  "inputs": [],
  "policy": {
    "approved_write_paths": ["src/main/kotlin/"],
    "denied_paths": [".git/", ".github/workflows/", ".bbranch/"],
    "protected_actions": ["merge", "bypass_checks", "change_policy"]
  },
  "execution": { "max_duration_seconds": 7200, "max_attempts": 1 },
  "delivery": {
    "mode": "outputs_only",
    "transport": {
      "allowed": ["git_push", "structured_text_v1"],
      "preferred": "git_push",
      "fallback_order": ["git_push", "structured_text_v1"]
    },
    "required_artifacts": [
      {
        "path": "src/main/kotlin/Hello.kt",
        "media_type": "text/x-kotlin",
        "required": true,
        "validation": ["brackets-balanced"],
        "max_bytes": 65536,
        "description": "Minimal Hello World"
      }
    ],
    "limits": { "max_total_bytes": 10485760 },
    "archive_before_cleanup": true
  }
}
```

The **digest** of the contract is the SHA-256 over the canonical form of this document:
the keys are sorted, the numbers keep their literal, and nothing else is normalised. The
same contract always produces the same digest, on every device.

---

## 4. What the module refuses at publish time

Every refusal carries a stable code, the field that carries it, a plain sentence and the
fix. The codes of this stage are:

`MALFORMED_CONTRACT`, `NO_DELIVERABLES`, `DUPLICATE_PATH`, `PATH_UNSAFE`,
`PATH_OUTSIDE_APPROVED`, `PATH_DENIED`, `UNKNOWN_VALIDATOR`, `MAX_BYTES_ABOVE_CAP`,
`EMPTY_TRANSPORT`, `UNKNOWN_TRANSPORT`, `UNSUPPORTED_MAJOR_VERSION`,
`UNSUPPORTED_MINOR_VERSION`, `UNKNOWN_SECURITY_FIELD`, `BRANCH_NOT_ALLOWED`,
`MEDIA_TYPE_MISSING`.

An **unknown field** in `policy`, `delivery` or `delivery.transport` is refused, because
those blocks decide what the agent is allowed to do. A newer **minor** version is refused
as well: the contract fails closed.

---

## 5. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries **142 unit tests**, all green, among them the 63 new tests of the
contract foundation.

The acceptance demonstration of the addendum is described in
[../poc-runbook.md](../poc-runbook.md) and it is run in the last stage of the addendum.
