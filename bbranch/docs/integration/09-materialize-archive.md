# Integration guide — stage 9 (materialize, attest, archive, close out)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage commits the delivery in one atomic commit, attests how it arrived, archives the
files on the device, and closes the task out.

**The host application has to do nothing new.** The integration of stage 6 applies
unchanged, and so does the one edit of stage 8.

---

## 1. What changed outside `bbranch/`

**Nothing.**

| File | What it does |
|---|---|
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/GitDataCommitter.kt` | The atomic commit: a blob per file, one tree, one commit, one update of the branch, and the read back of every file |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/Attestation.kt` | The trailers of the commit message |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/ArtifactManifest.kt` | The manifest of the artifacts |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/VerifiedArchive.kt` | The archive in the private storage of the app and its verification |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/EffectiveDiffChecker.kt` | The check of the changes that a tier A agent pushed itself |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/state/TaskStates.kt` | The three dimensions of the state and the transition table |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/state/TaskStatePanel.kt` | The panel that shows the three positions |
| `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/delivery/AttestationPanel.kt` | The panel "How this arrived" |

The state model is written down in
[bbranch/docs/state-transitions.md](../state-transitions.md).

---

## 2. The commit

The files of the delivery are written in **one** commit through the Git Data API:

1. a blob per file,
2. one tree, built on the tree of the commit the branch points at,
3. one commit, with the trailers of the attestation,
4. one update of the branch,
5. the read back of every file.

Nothing is written half way, so the branch never carries a part of a delivery.

The commit is **idempotent**: the operation id carries the digest of the delivery. A second
commit of the same delivery writes nothing and reports that it was already there.

## 3. The attestation

The trailers of the commit message:

```
delivery-transport: structured_text_v1
agent-id: agent-42
envelope-digest: <the digest of the answer>
contract-digest: <the digest of the contract>
uploaded-by: <the operator, as the token sees it>
capability-reason: The operator answered that the agent can only reply with text.
```

The agent id is the one the envelope declared, and it is **not verified**: the report of an
agent is not a fact (decision D2). The trailers never carry a secret.

The panel **How this arrived** shows them on the screen.

## 4. The archive and the cleanup

The collected files are written into the private storage of the app, together with the
manifest of the artifacts:

| Field | Meaning |
|---|---|
| `artifact_id` | the identity of the artifact |
| `path` | the repository relative path |
| `media_type` | the media type of the file |
| `size_bytes` | the number of bytes |
| `sha256` | the digest of the bytes |
| `execution_id` | the execution that produced the file |
| `validation` | the result of the validation |
| `archive_location` | where the copy lives on the device |
| `archive_status` | the state of the copy |

The archive is read back and compared with the manifest. **Delete task branch** is only
enabled after the archive was verified, and the branch is only reported as deleted after
the provider confirmed that the reference is gone. A failure of the archive keeps the
branch.

## 5. The tier A path

The button **Check the changes of the agent** compares the branch with the commit the
branch was cut from and checks every change against the frozen policy: the additions, the
modifications, the deletions, the renames, the symlinks and the submodules. A change that
breaks the policy is shown as a violation and blocks the collection.

Both tiers therefore meet the same bar.

## 6. Where the module stores what

| What | Where |
|---|---|
| the collected output file | `filesDir/bbranch/<taskId>/<fileName>` |
| the record of the task | `filesDir/bbranch/task/task.txt` |
| the record of a collected artifact | `filesDir/bbranch/artifacts/<taskId>/<fileName>.record` |
| the draft of the setup | `filesDir/bbranch/drafts/<taskId>.json` |
| the published contract | `filesDir/bbranch/contracts/<taskId>.json` |
| the template of the operator | `filesDir/bbranch/templates/<templateId>.json` |
| the journal of the operations | `filesDir/bbranch/operations/<operationId>.done` |
| **the archive and its manifest** | `filesDir/bbranch/archive/<taskId>/` |
| the GitHub token | nowhere: it is only in the memory of the process |

## 7. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries **249 unit tests**, all green.

The acceptance demonstration of the addendum is written down in
[../poc-runbook.md](../poc-runbook.md), and the evidence of a successful run in
[../manual-test-record.md](../manual-test-record.md).
