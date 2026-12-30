# Gitana agent access and submission design

30 Dec 2026 · @Douglas John

Gitana recognises four submission methods, and every task provides read access for all agent classes. Sections 1–5 cover read access and handoffs; sections 6–8 cover submission.

## 1. Scope and current behaviour

1.1. In scope: read access and deliverable submission for Build Branch tasks. RORG stays read-only and is not a submission method.

1.2. Agents take part in the order C → B → A, and absent classes are skipped ([Coding Standards](https://github.com/inscope-xlabs/gitana/blob/main/docs/Coding%20Standards.md)).

1.3. Current behaviour, from `main` at commit `6100030`:

- Access is granted by hand through **Repository access**. I found no profile saved at task creation.
- Default paths are the folders of the files written at provisioning. Paste mode includes none of them automatically.
- One verified gateway is selected automatically. With several, one must be chosen.
- Paste mode takes named files, up to 256 KiB in total, and revokes its grant after fetching.

## 2. Design

2.1. **Access profile.** One per task, stored encrypted on the device, outside the task branch.

| Field | Value |
| --- | --- |
| Gateway | Recorded gateway ID, or empty |
| Visibility | Public or private, taken from the repository |
| Credential | None, inherit, or a named credential ID (never the token) |
| Read scope | Task folder plus listed source paths, or whole repository (`*`) |
| State | `READY` or `NOT_READY` with a reason |

2.2. **Creation.** Every creation path writes the profile. The operator confirms the read scope on the creation screen. The profile becomes `READY` once the branch exists and the gateway and credential checks pass.

2.3. **Handoff.** The operator picks the agent’s class. Gitana pins the current branch head and issues that class’s access:

| Class | Route | Agent receives | Lifetime |
| --- | --- | --- | --- |
| C | `RORG-PASTE` | File list and file contents | Grant revoked after fetch |
| B | `RORG-LINK` | Read-only link, in chat only | 15 minutes maximum |
| A | `RORG-DIRECT` | Instructions, with the token copied separately | 1 hour default, 24 hours maximum |

2.4. **Class C file selection.** Gitana expands the read scope into a file list and includes the list in the handoff. The operator ticks the files to send. The agent may ask for more from the list. Large selections are split into numbered parts within the limit.

2.5. **Carrying prior work.** Class C and B cannot apply patches, and RORG shows only committed files. Gitana therefore commits all unapplied patches and notes as files in the handoff folder, unapplied, with their base commit.

### 2.6 Handoff index and files

2.6.1. **Short message.** The chat handoff carries only the task ID, class, stage, repository, commit SHA, index location and access details. The assignment itself lives in branch files.

2.6.2. **Folder.** Each handoff adds a numbered folder and never edits an earlier one. It reuses `TASK.md`, `AGENTS.md` and `task.json`, which provisioning already writes.

```
.bbranch/tasks/<taskId>/handoff/003/
  INDEX.md      assignment and links
  stage.md      role, stage, gates, write paths
  scope.md      readable files and sizes
  prior/        patches and notes, in order
  return.md     what to send back, and how
```

2.6.3. **Index tiers.** Every entry gives a path or URL, its purpose, its size and when to read it.

| Tier | Rule | Typical entries |
| --- | --- | --- |
| Required | Read before starting | `stage.md`, `AGENTS.md`, `TASK.md`, `return.md`, patches this stage builds on |
| Optional | Read if it helps; the index says when | Design notes, earlier review notes, related tests |
| On demand | Read only when its stated trigger occurs | Other source files, older handoffs, logs |

2.6.4. **Delivery by class.**

| Class | How it reads the index | Optional and on demand |
| --- | --- | --- |
| C | Index and required files are pasted | Agent asks by name; operator pastes |
| B | Opens full GET links | Opens a link when needed |
| A | Reads paths with its grant token | Fetches when needed |

2.6.5. **Links for Class B.** A RORG link contains its token, so it cannot be committed. For private repositories, the gateway turns the index paths into full links when it serves the file. This needs a gateway change and redeployment. For public repositories, the committed index can use GitHub raw links pinned to the content commit, until delivery is limited to private repositories.

2.6.6. **Token budget.** Keep `INDEX.md` under 4 KiB. Show the total size of the required tier before handoff, and warn above 32 KiB. Both figures are proposed starting limits.

## 3. Invariants

**Creation**

- **INV-01.** Every task has exactly one access profile.
- **INV-02.** Creating a profile issues no grant and sends nothing to any agent.
- **INV-03.** RORG being unavailable never blocks task creation.
- **INV-04.** A task uses only its recorded gateway. Gitana never substitutes another silently.

**Security**

- **INV-05.** RORG access is read-only and never changes write paths or delivery.
- **INV-06.** No agent receives a token for the real repository or a gateway control key. The one exception to token-free access is the session PAT in section 7.
- **INV-07.** No grant token or link is stored in the profile, task branch, logs or audit records.
- **INV-08.** Each grant is pinned to one commit and fixed paths. A change needs a new grant.
- **INV-09.** Grant paths stay within the read scope. Only the operator can widen it, and each change is recorded.
- **INV-10.** All classes have the same read scope. Only the delivery method differs.

**Lifecycle**

- **INV-11.** An ended task gets no new grants.
- **INV-12.** Live grants are revoked at the next reconciliation after task end. Expiry is the hard limit.

**Handoff**

- **INV-13.** Repository content is marked as untrusted data, except the handoff files named under INV-17.
- **INV-14.** A handoff lists every unapplied prior patch, marked unverified.
- **INV-15.** A Class C handoff is never silently truncated. Missing files or parts are reported.

**Handoff files**

- **INV-16.** Only Gitana writes handoff folders. Agents are denied write access to them.
- **INV-17.** Only Gitana’s handoff files, `TASK.md` and `AGENTS.md` at the commit named in chat are instructions.
- **INV-18.** A numbered handoff folder is never edited after it is issued.
- **INV-19.** No committed file holds a token or a token-bearing link.
- **INV-20.** Every index entry has one tier, and every required entry resolves before the handoff is issued.
- **INV-21.** Optional and on demand content is never needed to understand the assignment or its limits.

## 4. Failure handling

| Condition | Behaviour |
| --- | --- |
| 4.1. No verified gateway | Task is created; profile is `NOT_READY`; offer gateway setup |
| 4.2. Several gateways, no default | `NOT_READY` until the operator chooses |
| 4.3. Private repository, no eligible credential or several | `NOT_READY`; ask the operator to add or choose one |
| 4.4. Gateway unreachable at handoff | No access issued; offer retry |
| 4.5. Scope path missing on the branch | Name the path; do not widen the scope |
| 4.6. Binary file, or one text file over the paste limit | Name the file; it cannot go by Class C paste |
| 4.7. Link expires during a Class B stage | Operator issues a new link |
| 4.8. Branch head moves during a stage | The old grant keeps its commit; the next handoff pins the new head |

## 5. Changes and acceptance tests

5.1. Changes needed:

1. Add the profile model and store, and write it from every task creation path.
2. Add a default gateway setting and a read scope field on the creation screen.
3. Add a class-based **Hand off to agent** action that reads the profile.
4. Extend Paste mode with folder listing, file selection and numbered parts.
5. Generate and commit the handoff folder, then pin the grant to the resulting commit.
6. Shorten `AgentPromptBuilder` to the message in 2.6.1.
7. Add link rendering for handoff indexes to the gateway.
8. Run reconciliation on task state changes. Today it is triggered from the app’s navigation screen.

5.2. Acceptance tests:

| Test | Passes when | Invariants |
| --- | --- | --- |
| Create with and without a gateway | Both tasks exist with a profile; no grant is issued | 01–04 |
| Hand off the same task to C, B, A | Same read scope; each reads an in-scope file | 08, 10 |
| Read outside scope; attempt a write | Both are refused | 05, 09 |
| Search storage, branch and logs | No token or link is found | 06, 07, 19 |
| End the task with a live link | Link is revoked at reconciliation; no new grant | 11, 12 |
| C patch handed to B, then A | Both find the patch in the index, marked unverified | 13, 14 |
| Selection over 256 KiB | Numbered parts arrive, with nothing dropped | 15 |
| Agent edits a handoff file, then a new handoff | The edit is rejected or not trusted; a new folder is issued | 16–18 |
| Agent reads only the required tier | It can state its assignment, limits and return format | 20, 21 |

5.3. Private repository reads, token-based direct reads and automatic task-end revocation still need live testing ([access guide](https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-agent-access-guide-v1.md), section 7).

## 6. Submission methods

6.1. **Four methods, three levels.** These are distinct methods, each with its own instructions, intake, validation and authority.

| Level | Method | Classes | Repository writer | State at `6100030` |
| --- | --- | --- | --- | --- |
| 1 | `git_push` | A | Agent writes the session repository; Gitana transfers | Direct push only; section 7 not built |
| 2 | `surface_link_v3` | A, B | Gitana, after approval | Not implemented |
| 3 | `unified_diff_v1` | A, B, C | Gitana | In the code |
| 3 | `structured_text_v1` | A, B, C | Gitana | In the code |

6.2. **Eligibility is a hard rule.** The methods available are those allowed by the class, the build, the frozen task and the task profile. A task may narrow them, never widen them. An agent cannot declare a higher class in its submission.

6.3. **No silent switching.** If a method fails or is unavailable, Gitana states why and requires an explicit permitted alternative.

6.4. **One pipeline.** Each method has its own adapter producing a candidate delivery. All then pass contract and policy checks, approval, materialisation, and a delivery record that keeps method, writer, baseline and evidence.

6.5. **Private repositories.** All delivery methods will be limited to private repositories, with in-app transfer. Until that change lands, current behaviour applies to the diff and text methods.

6.6. **Surface Link operations.** `surface_link_v3` has exactly `read`, `edit` and `submit`. Control commands, including the token request, add no repository operation. Its relay holds no repository credential.

6.7. **Dossier.** It manages the delivery lifecycle and is not a method. The current dossier profile stays limited to `pull_request` with `unified_diff_v1` until a new profile is approved and versioned.

6.8. **Contracts.** New contracts list allowed and preferred methods and who selects, in a new contract version. Contracts 1.1–1.3 keep their bytes, digests and meaning, and never gain a method or class implicitly.

## 7. git\_push session

7.1. **Session repository.** A private repository created during provisioning, separate from the real one. It holds only the task files, handoff folder and needed source, without history. Nothing for a task exists outside the official task.

7.2. **Provisioning screen.** It shows each stage, elapsed time and whether Gitana is working or waiting on you. It resumes after backgrounding or app restart. Cancelling removes the repository and PAT.

| Order | Step | Actor |
| --- | --- | --- |
| 1 | Check prerequisites | Gitana |
| 2 | Create the repository, name and description | Gitana |
| 3 | Create a PAT for that repository only and paste it | Operator |
| 4 | Verify and encrypt the PAT; start the maximum-life clock | Gitana |
| 5 | Seed the repository and handoff folder | Gitana |
| 6 | Hand off the Surface Link and gateway address | Operator |
| 7 | Create a temporary key pair | Agent |
| 8 | Request the token through the Surface Link, sending the public key | Agent |
| 9 | Match the fingerprint and approve the request | Operator |
| 10 | Encrypt the PAT to the key; deliver once through the gateway | Gitana |
| 11 | Work and push to `submit/<taskId>` | Agent |
| 12 | Pin the commit and check the changes | Gitana |
| 13 | Approve, or return for rework with the same PAT | Operator |
| 14 | Revoke the PAT, transfer the work, delete the repository | Gitana |

7.3. **Token handling.** The PAT never appears in chat, files or logs. Delivery uses RSA-OAEP with SHA-256 for both digest and MGF1. A script loads it into Git’s memory cache without printing it. The agent can still read it, so scope, expiry and revocation are the real limits.

7.4. **Maximum session life.** A `git_push` deadline, independent of task pause or waiting, proposed at 24 hours. At the deadline the PAT is revoked. The task stays open.

7.5. **Guaranteed revocation.** The gateway also holds a second encrypted copy that it can decrypt, only to revoke on a timer if the phone is off. It uses GitHub’s [credential revocation endpoint](https://docs.github.com/en/rest/credentials/revoke), which notifies the token owner. This component is separate from the Surface Link relay.

7.6. **Invariants.**

- **GP-01.** The session PAT reaches only its session repository.
- **GP-02.** The delivery copy is released once, only after operator approval.
- **GP-03.** No PAT outlives its maximum session life.
- **GP-04.** Gitana transfers only the pinned, approved commit.
- **GP-05.** The operator’s own token never reaches an agent.
- **GP-06.** Every ended, cancelled or failed session leads to revocation and repository deletion.
- **GP-07.** Rework after revocation needs a new PAT and session.

## 8. Surface Link, first slice

8.1. `git_push` depends on the Surface Link for its token request. The first slice therefore contains only pairing, the request command and its status reply. `read`, `edit` and `submit` follow later.

8.2. The request command returns a status, never a token. The link is visible in chat, so the fingerprint match and approval protect the request.

8.3. Before building, test that each target agent can open the composed link and reach the gateway.

## 9. Open decisions

Each default is a proposal until you accept it.

| ID | Question | Proposed default | Alternative |
| --- | --- | --- | --- |
| OD-1 | Initial read scope? | Task folder plus listed paths; whole repository is one explicit tap | Whole repository by default, which exposes every committed file |
| OD-2 | Does a default gateway satisfy D-RORG-04? | Yes, if shown and changeable at creation; record an addendum | Choose a gateway every time |
| OD-3 | Can the operator turn access off for a task? | Yes, on the task screen; on by default | Always on |
| OD-4 | Existing tasks? | Create the profile when first opened | New tasks only |
| OD-5 | Selection over the paste limit? | Split into numbered parts | Refuse, as today |
| OD-6 | Private repository links for Class B? | Gateway renders them when serving the index | Put required links in the chat message, which keeps it longer |
| OD-7 | May patches and notes be committed on public repositories? | Yes, after showing the operator that they become public | Paste or attach them in chat |
| OD-8 | How is agent class established? | Operator declares it at handoff, recorded as unverified, despite the no-agent-identity decision for RORG | Agent registry with evidence |
| OD-9 | Is the method chosen per task or per handoff? | Per handoff or stage, within the task’s allowed list | One method per task |
| OD-10 | What happens to pushed, unapproved work at the deadline? | Gitana saves the commit on the device, deletes the repository, and a new session resumes from it | Keep the repository until the operator decides |
| OD-11 | Contract field name? | `delivery.submission_methods` in a new version | Keep `delivery.transport` |

Sources: [agent classes and routes](https://github.com/inscope-xlabs/gitana/blob/main/docs/agent-classes-and-routes.md), [RORG decision register](https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/decision-register.md), and the application code at the commit in 1.3.
