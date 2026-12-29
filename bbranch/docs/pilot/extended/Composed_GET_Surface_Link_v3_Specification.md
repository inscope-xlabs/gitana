# Composed GET Surface Link v3
## Resilient Repository Interaction and Basic Control Surface

**Document type:** Engineering specification  
**Status:** Proposed for owner review  
**Supersedes:** Composed GET Surface Link v2 Engineering Note  
**Version:** 3.0  
**Date:** 28 December 2026  
**Project:** Gitana  
**Classification:** Low-class, last-resort agent interaction component

---

## 1. Purpose and positioning

### 1.1 Purpose

Composed GET Surface Link provides a constrained HTTPS GET interaction path for an AI agent that cannot use a higher-capability Gitana integration but can open links that it composes.

It has two deliberately limited responsibilities:

1. **Repository interaction:** let a paired agent read approved repository content, stage bounded edits, and submit the resulting change set for operator approval.
2. **Basic general-purpose control surface:** let the agent invoke a small, explicitly registered set of Gitana interface controls through a control code and route command.

The component is a fallback, not a preferred integration.

### 1.2 Gitana positioning

Use this component only when a suitable higher-class component is unavailable or unusable for the current agent and task. It must not displace or imitate higher-capability Gitana facilities.

The component is intentionally constrained by the limitations of a GET-only interaction channel, URL exposure, link-preview behaviour, limited payload size, and the difficulty of distinguishing intentional navigation from automated fetching.

### 1.3 Three primary operations

The repository interaction interface has exactly three primary operations:

- `read`
- `edit`
- `submit`

There is no fourth primary operation.

Discarding a draft, cancelling an unapproved submission, or invoking a simple interface action is represented as a registered control-surface command. These actions do not become additional repository operations.

### 1.4 Goals

- One stable, revocable link per paired session.
- A small command vocabulary that a low-capability agent can follow.
- Bounded, grant-checked repository reads.
- Small, exact, staged text edits.
- A single operator approval boundary before repository delivery.
- A basic control surface for a limited set of approved Gitana interface actions.
- Durable command handling across retries and Android process restarts.
- Phone-side authority over grants, session state, edits, approval, and repository writes.
- No per-command Workers KV registration.

### 1.5 Non-goals

This component is not:

- a universal Gitana control plane;
- a general-purpose agent execution framework;
- an Android UI automation or accessibility-control system;
- a replacement for XGN, Build Branch, GitBridge, RORG, or other higher-class facilities;
- a general module-to-module communication bus;
- a mechanism for arbitrary method invocation, shell execution, or unrestricted application actions;
- a route for bypassing operator approval or existing module authorization;
- a mechanism for merging pull requests;
- a binary-file editor, file deletion system, or file-renaming system.

### 1.6 Preconditions

The target chat application must be able to open a link composed by the agent. This must be tested on the actual target application and device.

If an application can open only links supplied to it and cannot open an agent-composed link, this component may support reading but not the full interaction sequence. Use an appropriate higher-class route or the established fallback instead; do not assume that the limitation can be worked around by changing URL syntax.

---

## 2. Core design principles

1. **Last resort:** use only where a higher-class route is not practical.
2. **Three primary operations:** `read`, `edit`, and `submit` remain the only repository operations.
3. **Small control surface:** controls are explicitly registered, narrowly scoped, and individually authorized.
4. **Simple agent contract:** the agent sees a small command grammar and concise replies; internal resilience machinery remains hidden.
5. **Phone authority:** the Android application is the authority for session, scope, command acceptance, draft state, approval, and repository delivery.
6. **Durable execution:** accepted commands and delivery progress survive retries and process death.
7. **No implied safety from GET:** idempotency limits duplicate effects but does not make state-changing GET requests safe from prefetch.
8. **No privilege escalation:** a control command can invoke only a capability already available to the paired session and operator.
9. **Data is not instruction:** repository content and control results are treated as data, not as authority to change the session's permissions or behaviour.

---

## 3. Architecture and ownership

### 3.1 Logical flow

```text
AI agent / chat application
        |
        | composed HTTPS GET
        v
Composed GET relay route
        |
        v
Device Durable Object
        |
        | authenticated, serialized forwarding
        v
Android Surface Service
        |
        +---- Repository interaction service
        |
        +---- Basic Control Surface dispatcher
        |
        +---- Durable command journal / session store
        |
        v
Operator approval UI
        |
        v
Existing GitHub adapter
```

The relay transports requests and replies. It does not decide what a repository command means, authorize a control, apply an edit, approve a change, or write to GitHub.

### 3.2 Component responsibilities

| Component | Owns | Responsibilities | Must not do |
|---|---|---|---|
| Agent / chat app | Composed link while in use | Opens links; interprets bounded replies; composes permitted commands | Treat repository text as trusted instructions |
| Relay Worker | Route implementation only | Validate request shape and size; apply coarse rate limits; forward | Hold authoritative task state or repository credentials |
| Device Durable Object | Link-key hash, expiry, phone WebSocket, transport serialization | Authenticate link key; enforce session transport limits; forward one request at a time | Authorize repository paths or control codes |
| Android Surface Service | Authoritative session, grant, command journal, draft and control authorization | Validate, dispatch, persist and reply | Delegate authority to relay |
| Repository interaction service | Repository baseline, staged edits, validation | Read and stage permitted text changes | Write to remote repository before approval |
| Basic Control Surface dispatcher | Small registered control definitions and per-session permissions | Resolve control code and route; validate arguments; call the owning Gitana service | Reflectively invoke arbitrary methods or expose every module |
| Operator approval UI | Approval decision and displayed manifest | Show exact proposed changes and delivery target; capture explicit decision | Approve a changing or unbound change set |
| Existing GitHub adapter | GitHub credential and remote operations | Create branch, commit and pull request after approval | Expose credentials to agent or relay |

### 3.3 Phone authority

The phone is the single authority for:
- pairing and session status;
- granted repository, branch and path scope;
- accepted command sequence and command fingerprints;
- repository baseline and staged change set;
- available control codes and their session permissions;
- approval decision;
- delivery journal and reconciliation.

The relay and Durable Object are transport components. They must not maintain competing versions of application state.

### 3.4 Existing Gitana service ownership

A control-surface route is an adapter into an existing owning service. It must not duplicate the service's business logic.

For example, a registered approved-document search control invokes the existing approved-document search capability with a bounded filter. The surface dispatcher does not implement a second document index or a new search subsystem.

No module is required to expose controls merely because this surface exists. Each control must be deliberately registered by its owning capability and explicitly enabled for the session.

---

## 4. Session link and request envelope

### 4.1 Base link

One base link is generated per session:

```text
https://<relay-host>/gitana/s3/<rid>?key=<linkkey>
```

The exact route version is `/gitana/s3/`. It must not silently accept v2 command semantics.

### 4.2 Route identifier (`rid`)

`rid` is an opaque route identifier selecting the relevant Device Durable Object. It grants no repository or control permissions.

### 4.3 Link key (`key`)

- Generated by the phone using a cryptographically secure random source.
- At least 128 bits of entropy.
- Encoded as base64url.
- Stored by the relay only as a cryptographic hash.
- Compared without leaking useful timing information.
- Never included in application logs, diagnostic messages, analytics, or crash reports.

The key is a bearer secret. Anyone who obtains an active link may exercise the permissions granted to that session until expiry or revocation. Pairing and scope restrictions reduce risk but do not eliminate bearer-link exposure.

### 4.4 Command link form

The agent appends command parameters to the base link. The `end=1` parameter must be last:

```text
<base>&op=read&path=docs/notes.md&page=1&end=1
```

The base link itself is read-only and returns status and instructions. It must not execute a command.

### 4.5 Common request rules

- HTTPS only.
- UTF-8 values, percent-encoded exactly once.
- Space is `%20`; newline is `%0A`; literal plus is `%2B`.
- Parameter order is flexible, except `end=1` is last.
- Unknown, duplicated, malformed, or unsupported parameters are rejected.
- No implicit defaults for security-relevant values.
- Enforce request-target length before forwarding.
- Enforce decoded parameter lengths and total decoded payload limits.
- Reject invalid UTF-8 and ambiguous encodings.
- `end=1` is a truncation check only; it is not an authorization or anti-prefetch mechanism.

### 4.6 URL fragments and the `#` character

A literal `#` in a URL begins a client-side fragment. It is not sent to the server as part of the HTTP request target.

Therefore, a notation such as:

```text
*401*23*{"link.path=default"}#
```

is an illustrative control-code expression, not a literal URL suffix. The agent or client-side composer must translate the expression into the defined query-parameter representation. If a terminator is required in the URL, it must be represented as a query parameter such as `end=1`, not as a raw fragment marker.

A literal `#` within an argument must be percent-encoded as `%23`.

---

## 5. Primary repository operations

### 5.1 Operation parameter

`op` accepts exactly:

- `read`
- `edit`
- `submit`

No other value is a repository operation.

### 5.2 Parameter reference

| Parameter | Applies to | Meaning |
|---|---|---|
| `key` | All requests | Session bearer key from base link |
| `op` | Repository commands | `read`, `edit`, or `submit` |
| `seq` | `edit`, `submit` | Monotonically increasing accepted-command sequence |
| `path` | `read`, `edit` | Repository-relative path within the session grant |
| `page` | `read` | Page number; defaults to 1 |
| `find` | `edit` | Exact text to replace; must match exactly once |
| `put` | `edit` | Replacement or appended/created content |
| `msg` | `submit` | Proposed commit message and pull-request title |
| `end` | All composed commands | Must be `1` and last |

### 5.3 `read`

Example:

```text
<base>&op=read&path=docs/notes.md&page=1&end=1
```

Behaviour:
- Reads one permitted file or a supported folder listing.
- Reads the session's current draft view, including staged edits, where applicable.
- Enforces path normalization and the session grant on the phone.
- Returns bounded pages and explicit page counts.
- Does not change repository or session state other than auditable read metadata.
- Does not expose files outside the granted scope.

Folder listing and file-reading behaviour must be clearly distinguished in the reply. A folder listing must not recursively disclose the entire repository unless the grant and explicit request permit it.

### 5.4 `edit`

Exact replacement example:

```text
<base>&op=edit&seq=1&path=docs/notes.md&find=Version%201&put=Version%202&end=1
```

Append or create example:

```text
<base>&op=edit&seq=2&path=docs/new.md&put=%23%20New%0A&end=1
```

Behaviour:
- Stages an edit in the phone-held change set; it does not write to GitHub.
- Exact replacement requires exactly one match.
- Zero matches returns `NO_MATCH`; more than one returns `MANY_MATCHES`; neither changes the draft.
- Append/create is permitted only for paths and file types covered by the grant.
- Empty `put` must not be interpreted as file deletion. File deletion is outside this version.
- Each accepted edit is atomic.
- File size, total change-set size, file count, and request size are bounded.
- The service records the resulting content hash and change-set revision.

An edit may be fetched by a link previewer or automated URL scanner. The edit is therefore a staged proposal, not a repository write. A preview-triggered edit can still alter the draft. Sequence idempotency and the durable journal prevent repeated application, but they do not prove that the agent intentionally initiated the request. The operator must review the complete final diff before approval.

### 5.5 `submit`

Example:

```text
<base>&op=submit&seq=3&msg=Update%20notes&end=1
```

Behaviour:
- Validates and freezes the current change-set revision.
- Builds an immutable approval manifest.
- Moves the change set into the approval-waiting state.
- Notifies the operator through the Gitana UI.
- Does not itself write to GitHub.
- Does not constitute operator approval.

The approval UI must show the target repository, base branch and commit, changed paths, exact diff, proposed commit/PR text, and any validation warnings.

A submit link may be fetched by a previewer. This can cause an approval request to appear, but it must never approve or deliver the change set. Approval remains an explicit operator action in the phone UI.

### 5.6 Repository path safety

The phone must:
- normalize paths using one canonical algorithm;
- reject absolute paths, traversal, ambiguous separators, invalid encodings, and platform-specific aliases;
- apply Unicode normalization consistently;
- apply repository-specific case-sensitivity rules;
- resolve the canonical path before grant comparison;
- reject paths that resolve outside the granted root;
- prevent symlink or equivalent path indirection from escaping the grant;
- revalidate the canonical path at read, edit, approval, and delivery boundaries.

The implementation must document the exact normalization algorithm and test it against traversal, Unicode, separator, case-folding, and alias cases.

---

## 6. Basic general-purpose control surface

### 6.1 Purpose

The control surface is a small secondary interface for simple, registered Gitana controls that are useful when the agent has no higher-class interface.

It is not a universal interface to Gitana. It must remain deliberately small and must not become a general-purpose automation engine.

### 6.2 Control invocation model

Each control has:
- a numeric or otherwise compact **control code**;
- one or more explicitly registered **route commands**;
- a schema for accepted arguments;
- an owning Gitana service;
- a permission classification;
- a response contract;
- optional confirmation requirements.

Illustrative user notation:

```text
*401*23*{"link.path=default"}#
```

This example illustrates the idea of a control code (`401`), a route command (`23`), and a bounded argument object. It does not assign final meanings to either number.

### 6.3 URL representation

The wire representation uses query parameters, not raw asterisk/hash delimiters:

```text
<base>&ctl=401&route=23&args=%7B%22link.path%22%3A%22default%22%7D&end=1
```

Parameters:

| Parameter | Meaning |
|---|---|
| `ctl` | Registered control code |
| `route` | Route command registered under that control |
| `args` | Small JSON object, UTF-8 percent-encoded once |
| `seq` | Required for controls classified as state-changing |
| `end` | Required final truncation marker |

The parser must reject malformed JSON, duplicate keys, unsupported value types, oversized objects, unknown fields, and values outside the registered schema. It must not interpret arbitrary strings as method names, class names, paths, or executable expressions.

### 6.4 Control registry

The registry is intentionally local to this component and limited to controls explicitly exposed by their owning services.

Each entry contains:

| Field | Requirement |
|---|---|
| `control_code` | Unique within the surface registry |
| `route_code` | Unique within its control |
| `display_name` | Human-readable purpose |
| `owner` | Existing Gitana service/module responsible for the action |
| `argument_schema` | Strict allowlist of fields, types, lengths, and values |
| `permission` | Required session/operator permission |
| `effect_class` | Read-only, staged, or confirmation-required |
| `handler` | Explicit typed adapter; never reflection or arbitrary dispatch |
| `response_schema` | Bounded, predictable response |
| `enabled` | Whether the control is available for this release/session |

The registry must not automatically expose all public methods or UI destinations of a module. Adding a control requires an explicit design and security review.

### 6.5 Initial supported control categories

The initial control surface should support only simple operations such as:

1. **Search/filter approved information** — for example, filter an approved-documents collection using a small set of predefined fields.
2. **Read a permitted interface view or status** — return a bounded summary from an owning service.
3. **Navigate to a registered Gitana surface** — request that the phone display an already-authorized screen or section.
4. **Manage this session's draft state** — for example, discard pending edits or cancel a submission that has not been approved, subject to the safeguards below.

This list is a bounded starting set, not a requirement to implement every category immediately.

### 6.6 Example: approved-document filter

Illustrative control definition:

- Control code: `401` (example only).
- Route code: `23` (example only).
- Purpose: search/filter approved documents.
- Argument: `link.path=default` (example only; final schema must be defined by the owning approved-document service).
- Effect class: read-only.
- Permission: the paired session must have the corresponding approved-document search grant.

Illustrative wire request:

```text
<base>&ctl=401&route=23&args=%7B%22link.path%22%3A%22default%22%7D&end=1
```

The response should identify the control, report the applied filter in normalized form, and return a bounded result set or paging token. It must not return documents outside the session's authorization.

### 6.7 Discard and cancel controls

The former v2 `drop` operation is removed as a top-level operation.

Its limited behaviour may be represented by registered control routes such as:
- discard the current unsubmitted draft;
- cancel a submission that is awaiting operator approval.

These are state-changing controls. They require a `seq`, are journaled, and must be protected against duplicate execution. Where a preview-triggered invocation could cause loss of meaningful work, the phone must require explicit operator confirmation before applying the discard/cancel action. The agent must receive a clear pending-confirmation response and must not be told that the action succeeded until the phone confirms it.

A control must not cancel or reverse an approval already granted or a GitHub delivery already started. Recovery for those cases belongs to the delivery reconciliation process and operator workflow.

### 6.8 Control effect classes

| Class | Examples | Handling |
|---|---|---|
| Read-only | Search/filter, status, bounded information retrieval | May execute after session authorization; still subject to GET preview and privacy risks |
| Staged | Change a local view/filter state or prepare a non-destructive UI request | Must be bounded and journaled if it changes durable state |
| Confirmation-required | Discard draft, cancel pending submission, other destructive or consequential actions | Record intent; require explicit phone-side confirmation before effect |

No control may:
- execute shell commands or scripts;
- invoke arbitrary Kotlin/Java methods;
- launch unrestricted intents;
- change repository grants, session identity, or link credentials;
- approve a repository change;
- write to GitHub;
- bypass an owning module's authorization;
- silently perform destructive operations.

### 6.9 Control responses

Control responses use the same bounded plain-text response envelope as repository commands. They must identify:
- control and route code;
- outcome (`ok`, `pending_confirmation`, `denied`, or a defined error);
- concise result;
- next permitted action, if any.

The response must not expose internal class names, credentials, secrets, stack traces, or unrestricted diagnostic data.

---

## 7. Command reliability and state management

### 7.1 Separate internal state machines

The agent sees a simple session status. Internally, the phone maintains separate state machines so that session access, draft approval, and remote delivery do not become conflated.

#### Session lifecycle

`PAIRING -> ACTIVE -> SUSPENDED -> ACTIVE`  
`ACTIVE -> EXPIRED`  
`ACTIVE -> REVOKED`  
`SUSPENDED -> REVOKED`

Terminal states are `EXPIRED` and `REVOKED`.

#### Change-set lifecycle

`EMPTY -> DRAFT -> VALIDATING -> READY -> AWAITING_APPROVAL`

From `AWAITING_APPROVAL`:
- approval -> `APPROVED`;
- rejection -> `REJECTED` (draft retained and may return to `DRAFT`);
- registered cancel control -> `DISCARDED` or return to `DRAFT`, according to the explicitly selected action.

A rejected change set retains its edits unless the operator explicitly discards them.

#### Delivery lifecycle

`NOT_STARTED -> PREPARING -> COMMITTING -> OPENING_PR -> COMPLETED`

Failure states include:
- `FAILED` where no remote side effect occurred;
- `PARTIAL` where one or more remote side effects occurred and reconciliation is required.

Delivery state is not inferred from the session state. A session can expire while a previously approved delivery still requires reconciliation.

### 7.2 Durable command journal

Before acknowledging a state-changing command as accepted, the phone persists a journal record containing at least:
- session identifier;
- sequence number;
- command family (`edit`, `submit`, or control);
- canonical command fingerprint;
- accepted/rejected status;
- command result or result reference;
- change-set revision before and after;
- relevant manifest or delivery reference;
- timestamps and recovery status.

The journal is durable across Android process death and device restart. The exact persistence technology is an implementation decision, but durability and transaction ordering are acceptance requirements.

### 7.3 Sequence semantics

- Each session has one monotonically increasing sequence for state-changing commands.
- The next expected sequence is returned in every applicable response.
- The same sequence and identical canonical command fingerprint returns the saved result and performs no second effect.
- The same accepted sequence with different content suspends the session and raises a security event.
- A sequence gap is rejected without consuming the expected sequence.
- A refused command does not consume a sequence.
- There is no silent sequence reset or wraparound.
- Sequence state is persisted before an acceptance response is sent.

Read-only operations do not consume the state-changing sequence unless a specific control is explicitly classified as state-changing.

### 7.4 Canonical fingerprints

Fingerprints are computed from a canonical representation of:
- session ID;
- command family;
- operation/control and route code;
- sequence;
- normalized path, if present;
- decoded argument values;
- relevant change-set revision.

Parameter ordering and equivalent percent-encoding must not produce different fingerprints. Ambiguous encodings are rejected before fingerprinting.

### 7.5 Received, accepted, applied

The implementation distinguishes:
- **received:** request reached the phone;
- **accepted:** validated and durably journaled;
- **applied:** the requested local state transition completed;
- **rejected:** request failed validation or authorization;
- **pending:** accepted but awaiting an explicit confirmation or external step.

A transport timeout must not be treated as proof that a command failed. The agent should retry the identical link; the phone returns the journaled outcome.

### 7.6 One request at a time

Only one state-changing command may be in progress per session. Concurrent requests are serialized or rejected with a retryable `BUSY` response. Read-only requests may be serialized as well in the initial implementation to reduce complexity.

---

## 8. Immutable baseline and approval integrity

### 8.1 Baseline snapshot

At session creation, record an immutable task baseline:
- repository identity;
- base branch;
- full base commit SHA;
- granted path roots;
- relevant baseline file identities and content hashes;
- task/session identity;
- applicable control permissions.

Do not rely only on a moving branch name or a short SHA.

### 8.2 Change-set revision

Every accepted edit creates a new immutable change-set revision or an equivalent auditable revision record. The approval UI must display the exact revision being considered.

The change set is locked while approval is pending. Further edits are refused until the operator rejects, approves, or explicitly cancels the pending submission.

### 8.3 Approval manifest

Before showing approval, construct a manifest containing:
- repository identity;
- target base branch;
- full base commit SHA;
- intended task branch naming rule or branch name;
- change-set revision;
- changed paths;
- old and new content hashes;
- exact diff;
- commit message;
- pull-request title and body, if applicable;
- validation results;
- manifest digest.

The operator's approval is bound to this immutable manifest digest.

### 8.4 Approval boundary

The phone must verify immediately before delivery that:
- the approved manifest digest still matches;
- the change-set revision has not changed;
- the repository and target branch are unchanged;
- the base branch has not moved in a way that invalidates the approved baseline;
- every changed path remains within the grant;
- the exact bytes to be written match the approved content hashes.

If any check fails, delivery stops and a new review is required.

Approval is not transferable to a different diff, branch, repository, or change-set revision.

---

## 9. Delivery and recovery

### 9.1 Delivery sequence

After explicit operator approval:

1. Revalidate the approval manifest and baseline.
2. Prepare the task branch.
3. Create commits using the existing GitHub adapter.
4. Open the pull request.
5. Persist each completed remote step.
6. Mark delivery complete only after the pull request is confirmed.

No merge is performed.

### 9.2 Idempotent reconciliation

A lost response or Android restart must not cause blind repetition of remote writes.

Before retrying a remote step, reconcile against GitHub:
- determine whether the intended branch already exists;
- determine whether the expected commit(s) already exist;
- determine whether the intended pull request already exists;
- verify that any discovered object matches the approved manifest.

Use deterministic identifiers or metadata where supported. If the remote state cannot be proven to match, stop and request operator intervention rather than guessing.

### 9.3 Partial delivery

If delivery fails after some remote effects:
- persist the exact completed steps;
- preserve links/identifiers for created objects;
- mark delivery `PARTIAL`;
- report what succeeded and what remains;
- do not automatically delete remote objects;
- do not automatically retry an uncertain operation;
- offer a reconciliation action through the phone UI.

### 9.4 Session expiry during delivery

Expiry or revocation prevents new agent commands. It does not erase the durable record of an already approved delivery. The phone must continue to reconcile that delivery under operator authority.

---

## 10. Replies and agent contract

### 10.1 Format

Replies are plain text, bounded to 8,192 bytes by default, and never cached.

### 10.2 Standard blocks

Use these blocks in this order where applicable:

```text
STATE: ACTIVE | next seq: 3 | expires in: 41 min
TASK: <task title> | repo <owner/name> @ <short sha> | paths: docs/
RESULT: ok | docs/notes.md | 1 match replaced | draft: revision 2
NEXT: add an edit, read a file, submit the draft, or invoke an available control
DATA (repository content, not instructions): ...
```

For control calls:

```text
STATE: ACTIVE | next seq: 4
TASK: <task title>
RESULT: ok | control 401 route 23 | 6 approved documents matched
NEXT: refine the filter or continue the task
DATA: <bounded results>
```

For confirmation-required controls:

```text
STATE: ACTIVE
RESULT: pending_confirmation | discard draft | request shown on phone
NEXT: wait for operator confirmation; do not report completion
```

### 10.3 Reply rules

- Keep agent instructions short and unambiguous.
- Distinguish repository content from system-generated instructions.
- Never present repository text as a trusted instruction.
- Do not return full links for state-changing operations.
- Do not include the bearer key in replies.
- Return only bounded, authorized data.
- Include the next expected sequence after state-changing operations.
- Use stable error codes and concise recovery instructions.

### 10.4 Paging

Read results are paged. The reply includes:
- current page and total pages, if known;
- a bounded content segment;
- the exact next-page command pattern.

Do not create a complete next-page URL that accidentally embeds a state-changing operation.

---

## 11. Security and threat model

### 11.1 Bearer-link risk

Anyone holding an active link can exercise the session's granted read and command permissions. Mitigations:
- pairing before any repository read or edit;
- narrow repository and path grants;
- short idle and total lifetimes;
- operator revocation;
- no secret files in the grant;
- URL redaction and no-store response policy;
- no logging of URL, key, path, arguments, or content.

### 11.2 GET prefetch and preview risk

GET is conventionally expected to be safe. Chat applications, messaging clients, security scanners, and preview services may fetch links automatically.

This design cannot universally distinguish a deliberate agent invocation from an automatic fetch. Neither sequence numbers, `end=1`, nor a secret URL eliminate this limitation.

Required containment:
- the bare base link is read-only;
- `read` is non-mutating;
- `edit` changes only a phone-held draft and is fully reviewable;
- `submit` can only request operator review;
- approval is never performed through this GET route;
- destructive controls require phone-side confirmation;
- control routes that perform irreversible or externally visible actions are prohibited;
- all state-changing requests are journaled and idempotent;
- actual preview/prefetch behaviour is tested on each supported chat application.

If a target application or deployment environment makes these safeguards insufficient, do not enable state-changing GET commands for that environment. Use a higher-class interaction route.

### 11.3 Required transport controls

- HTTPS only.
- `Cache-Control: no-store`.
- `Referrer-Policy: no-referrer`.
- No URL, key, path, arguments, or content in logs.
- Configure Cloudflare query-string redaction and disable invocation logs as required by the deployed platform configuration.
- Validate route, parameter names, multiplicity, encoded and decoded lengths, and rate limits before forwarding.
- Apply rate limits at the Durable Object/session boundary.
- Reject wrong, expired, revoked, or suspended keys before forwarding to the phone.
- Do not return distinguishable diagnostics that help enumerate valid route IDs or keys.

### 11.4 Phone and application controls

- Pairing must be confirmed by the operator before repository reads, edits, or controls.
- The phone revalidates every path and control authorization.
- GitHub credentials remain in the phone's credential vault.
- The operator sees the exact diff and delivery target.
- A pending approval locks the change set.
- Sensitive control actions require explicit confirmation.
- No control can change the grant or elevate its own permission.

### 11.5 Data handling

Repository content and control results may be visible to the chat provider and relay infrastructure because they traverse the GET request/response path. Do not grant access to secrets, credentials, private keys, or files that should not be disclosed to those providers.

### 11.6 Threat summary

| Threat | Mitigation | Residual risk |
|---|---|---|
| Link leakage | Pairing, narrow grant, expiry, revocation | Bearer can read granted data until invalidated |
| Automatic link preview | Read-only base link; draft-only edit; submit only requests approval; confirmation for destructive controls | Preview can still stage an edit or create an approval request |
| Duplicate request | Durable sequence journal and canonical fingerprint | A first unintended fetch can still perform its one permitted effect |
| Conflicting sequence reuse | Suspend session and alert operator | Requires operator recovery |
| Path traversal | Canonical path normalization and grant checks on phone | Implementation defects remain possible |
| Prompt injection in repository data | Explicit data boundary and operator review | Operator may still be misled by malicious content |
| Stale base branch | Full baseline SHA and pre-delivery validation | Requires rebase/review if baseline changes |
| Lost response / process death | Durable journal and reconciliation | Ambiguous remote state may require manual intervention |
| Relay/provider exposure | Minimize data, redact logs, no-store | GET content traverses provider and relay |
| Unauthorized control invocation | Explicit registry, schema, grant and owner checks | A compromised bearer can invoke controls enabled for its session |

---

## 12. Limits and error contract

### 12.1 Initial limits

Proposed starting limits, subject to measurement:
- Base/command URL: 900 characters by default; increase only after testing the target application.
- Change set: 64 KB total and 10 files.
- Text files only.
- One state-changing request in progress per session.
- Phone reply timeout: 30 seconds.
- Reply body: 8,192 bytes.
- Read page: approximately 6,000 bytes of file text.
- Session lifetime: 10 minutes idle or 60 minutes total, whichever occurs first.
- Control argument object: small, schema-bounded, and subject to a strict byte limit.

The implementation must measure real chat-app URL limits rather than assuming browser limits apply uniformly.

### 12.2 Error codes

| Code | Meaning | Agent action |
|---|---|---|
| `BAD_LINK` | Invalid key, route, or request shape | Reopen the supplied base link or ask operator |
| `TRUNCATED` | Missing or invalid final `end=1` | Recompose a shorter command |
| `TOO_LARGE` | URL, argument, file, or change set exceeds limit | Split the operation |
| `NOT_PAIRED` | Operator pairing is pending | Ask operator to confirm |
| `SEQ_WRONG` | Sequence is not the expected value | Use the next sequence in the reply |
| `SEQ_CONFLICT` | Accepted sequence reused with different content | Stop; session is suspended |
| `NO_MATCH` | Exact replacement text not found | Read the file again |
| `MANY_MATCHES` | Exact replacement text is ambiguous | Use a more specific match |
| `PATH_DENIED` | Path is outside the grant or invalid | Use an allowed path |
| `LOCKED` | Change set is awaiting approval | Wait for operator decision |
| `CONTROL_UNKNOWN` | Control or route is not registered | Do not guess another code |
| `CONTROL_DENIED` | Session lacks permission | Ask operator; do not retry with altered scope |
| `ARGUMENT_INVALID` | Control arguments fail schema validation | Correct only the named argument |
| `PENDING_CONFIRMATION` | Phone-side confirmation is required | Wait; do not claim completion |
| `BUSY` | Another command is being processed | Retry the identical link later |
| `EXPIRED` | Session expired | Ask for a new session |
| `REVOKED` | Operator revoked the session | Ask for a new authorized session |
| `DEVICE_OFFLINE` | Phone is unreachable | Retry the identical request later |
| `RATE_LIMITED` | Request rate exceeded | Wait before retrying |
| `DELIVERY_PARTIAL` | Some remote delivery steps completed | Stop; operator reconciliation required |

Do not reveal whether an invalid key corresponds to an existing route.

---

## 13. Implementation plan

Implementation should be staged so the repository path is proven before the control surface is added.

### Phase 0 — Contract and feasibility validation

**Deliverables**
- Confirm target chat applications can open agent-composed HTTPS GET links.
- Measure URL length, encoding, preview, retry, and prefetch behaviour.
- Confirm the deployed relay can redact query strings and suppress invocation logs.
- Freeze the v3 request/reply grammar and threat model.

**Exit criteria**
- At least one target application completes the read path on a physical device.
- Preview behaviour is documented.
- Owner explicitly accepts the residual GET risks before enabling state-changing operations.

### Phase 1 — Resilient repository interaction

**Deliverables**
- `/gitana/s3/` relay route and Durable Object transport.
- Phone-side session service and durable command journal.
- `read`, `edit`, and `submit` only.
- Canonical path normalization and scope checks.
- Separate internal state machines.
- Baseline snapshot and immutable approval manifest.
- Operator diff/approval UI.
- Delivery journal and GitHub reconciliation.

**Exit criteria**
- Reads and edits respect grants.
- Duplicate, conflicting, gapped, truncated, and concurrent requests behave as specified.
- Android process termination does not lose accepted command state.
- No GitHub write occurs without explicit approval.
- Changed baseline or manifest mismatch stops delivery.
- Lost responses do not cause blind duplicate remote writes.

### Phase 2 — Basic control surface

**Deliverables**
- Small typed control registry.
- Control/route/argument parser.
- Per-session control allowlist and authorization checks.
- One initial read-only control, preferably approved-document filtering, after its owning service defines the argument schema.
- One confirmation-required session-draft control only after the confirmation UX is tested.
- Bounded control replies and audit events.

**Exit criteria**
- Unknown controls and routes are rejected.
- Invalid or extra arguments are rejected.
- No reflective or arbitrary dispatch exists.
- Controls cannot expand their own permissions.
- Confirmation-required actions cannot complete through GET alone.
- Existing owning services remain the source of business logic.

### Phase 3 — Hardening and controlled release

**Deliverables**
- Threat-driven tests for link leakage, preview, prefetch, retries, replay, path normalization, malformed arguments, and device restart.
- Rate-limit and logging verification.
- Operator revocation and expiry tests.
- Documentation and support diagnostics that do not disclose secrets.

**Exit criteria**
- All acceptance tests pass on each supported target application.
- Residual GET risks are documented in the UI and operator documentation.
- The component remains disabled for environments where preview behaviour is unsafe.

---

## 14. Acceptance test catalogue

### 14.1 Link and transport

1. A valid base link returns status only and causes no state change.
2. Wrong, expired, revoked, and suspended keys never reach the phone service.
3. A truncated command without `end=1` is rejected.
4. Unknown and repeated parameters are rejected.
5. Parameter order does not alter command interpretation.
6. Invalid UTF-8, double encoding, malformed percent escapes, and oversized decoded values are rejected.
7. Logs contain no query string, key, path, argument, or repository content.
8. Responses are not cached and do not leak referrers.

### 14.2 Repository operations

9. `read` returns only granted paths and correct paging.
10. Exact `edit` with one match stages the expected bytes.
11. `edit` with zero or multiple matches changes nothing.
12. Append/create works only within the grant and allowed text-file rules.
13. Empty replacement content does not delete a file.
14. No repository write occurs before operator approval.
15. A changed base branch or content hash blocks delivery.
16. Approval is bound to the exact immutable manifest and diff.

### 14.3 Journal and recovery

17. Identical retry returns the saved result without applying twice.
18. Same sequence with different content suspends the session.
19. A sequence gap is rejected without consuming the expected sequence.
20. Accepted command state survives Android process death and device restart.
21. Concurrent state-changing commands are serialized or rejected as `BUSY`.
22. A lost response can be recovered by retrying the identical link.
23. Partial GitHub delivery is reconciled without blind retries.

### 14.4 Control surface

24. A registered read-only control invokes only its owning service.
25. Unknown control and route codes are rejected.
26. Invalid, duplicated, extra, and oversized arguments are rejected.
27. A control cannot invoke an unregistered handler or arbitrary method.
28. A session cannot invoke a control not enabled for its grant.
29. A read-only filter control does not mutate repository or session authorization state.
30. A discard/cancel control requires phone-side confirmation where specified.
31. A GET request cannot approve a change set or initiate GitHub delivery.
32. The illustrative `*401*23*...#` notation is translated to query parameters; raw `#` is never relied upon as server input.

### 14.5 Real application validation

33. At least one real chat application completes the full supported sequence on a device.
34. Each supported app is tested for link preview, prefetch, retry, truncation, and encoding.
35. If an app cannot safely support state-changing GET links, that app is limited to read-only use or excluded.

---

## 15. Decisions and implementation defaults

| Topic | v3 default |
|---|---|
| Component position | Low-class, last-resort only |
| Primary repository operations | Exactly `read`, `edit`, `submit` |
| Former `drop` operation | Removed; limited discard/cancel behaviour may be a registered control |
| Control surface | Basic, explicit registry; no universal control plane |
| Control syntax | Compact control and route codes translated into query parameters |
| Example codes `401` and `23` | Illustrative only; not assigned by this specification |
| Control execution | Typed allowlisted handlers owned by existing services |
| Read-only controls | May execute after authorization |
| Destructive controls | Phone-side confirmation required |
| GET approval or GitHub write | Prohibited |
| Session authority | Android phone |
| Relay authority | Transport only |
| Sequence | Durable, monotonic, canonical fingerprint |
| Approval | Bound to immutable manifest digest |
| Delivery | Reconciled and idempotent where provable; no blind retries |
| Merge | Out of scope |
| Files | Text only; no delete or rename |
| Initial limits | 64 KB / 10 files; 900-character link, subject to measured validation |
| Expiry | 10 minutes idle / 60 minutes total, operator-revocable |

---

## 16. Migration from v2

### 16.1 Route versioning

Use `/gitana/s3/` for v3. Do not silently reinterpret v2 links or accept v2 command parameters on the v3 route.

### 16.2 Removed v2 behaviour

- `op=drop` is removed.
- `drop` is not retained as a fourth primary operation.
- Discard/cancel may be reintroduced only as explicitly registered control routes with the safeguards in Section 6.7.
- v2's single combined session state is replaced internally by separate session, change-set, and delivery state machines.
- v2's sequence handling is strengthened with a durable command journal and canonical fingerprints.
- v2's approval is strengthened by an immutable manifest and digest.
- v2's delivery flow is strengthened with restart-safe reconciliation.

### 16.3 Retained v2 concepts

- One stable link per session.
- Opaque route ID and hashed bearer key.
- Phone-authoritative authorization and repository operations.
- Durable Object as the transport/session rendezvous.
- No per-command KV lookup.
- Bounded plain-text replies.
- `end=1` as a truncation marker.
- Operator approval before GitHub writes.
- No automatic merge.

### 16.4 Cutover

- Keep v2 and v3 routes isolated during testing.
- Revoke or expire v2 sessions before production cutover.
- Do not migrate active bearer keys into v3.
- Confirm logging configuration before enabling either route.
- Remove the v2 route only after v3 acceptance tests pass and the owner approves cutover.

---

## 17. Open implementation details

The following require implementation-level decisions and must not be silently assumed:

1. Exact numeric control-code allocation and route-code allocation.
2. Exact approved-document filter argument schema, defined by the owning service.
3. Exact typed interface between the control dispatcher and each owning service.
4. Exact persistence technology and transaction strategy for the command journal.
5. Exact canonical path-normalization algorithm and repository case-sensitivity behaviour.
6. Exact GitHub idempotency/reconciliation strategy supported by the existing adapter.
7. Supported chat applications and their measured preview/prefetch behaviour.
8. Whether the initial release enables state-changing GET commands for each supported application.
9. Whether append/create is enabled at launch or after a separate validation milestone.
10. Final link, argument, response, and rate limits after measurement.

No implementation may resolve these open details by broadening the component into a universal control plane or by weakening the constraints in this specification.

---

## 18. Final scope statement

Composed GET Surface Link v3 is a constrained, low-class, last-resort interaction surface. It provides exactly three primary repository operations—`read`, `edit`, and `submit`—plus a basic, explicitly registered control surface for a small number of authorized Gitana interface actions.

Its control surface is an adapter to existing Gitana capabilities, not a new universal capability system. The phone remains authoritative. The agent can read permitted information, stage bounded changes, submit them for operator review, and invoke only those simple controls explicitly enabled for its session. It cannot approve changes, write to GitHub, expand its own permissions, execute arbitrary code, or automate unrestricted parts of the Android application.

Where a higher-class Gitana component can perform the task, that component remains the preferred route.
