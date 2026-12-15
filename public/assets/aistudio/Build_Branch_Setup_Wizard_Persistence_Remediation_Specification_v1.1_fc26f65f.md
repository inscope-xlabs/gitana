# Build Branch Setup Wizard Persistence Remediation Specification
## Version 1.1 — Revised Review Draft

**Project:** Gitana — Build Branch (`bbranch`)  
**Scope:** Setup Wizard, Screen 1 (repository selection and GitHub authentication)  
**Status:** Proposed remediation specification, revised after source verification  
**Date:** 15 December 2026  
**Verified against:** `inscope-xlabs/gitana` `main` at commit `5fb32d0ed8eac55ffeab0ef598f929abd432f391` (15 December 2026)  
**Supersedes:** Version 1.0 (same date)

---

## 0. Revision summary (v1.0 → v1.1)

v1.0 was written from an earlier inspection. v1.1 was checked against the `bbranch` source and the pilot documents on `main`. The plan is applicable to the module; the changes below correct details that would otherwise have caused defects or rework.

| # | Change | Reason found in source |
|---|---|---|
| C1 | `GitHubTokenSource` contract is **kept as is** (synchronous `currentToken()` / `setToken(String?)`). The conceptual `suspend fun token()` is removed. The interface lives in `github/GitHubPort.kt`, not a file of its own. | The client and two ViewModels call it synchronously. |
| C2 | Persistence is **explicit** (`save` / `forget`), never triggered by `setToken`. `setToken` stays memory-only. | Both `TaskSetupViewModel.onTokenChanged` and `BuildBranchViewModel` call `setToken` on every keystroke. |
| C3 | The ViewModel's own history error swallowing is in scope, with a new history-status field in UI state. | `refreshLists()` and `lastUsedRepository()` use `runCatching{…}.getOrDefault(emptyList())`. |
| C4 | The destructive overwrite path is documented: a corrupt read returns empty and the next `record()` replaces the file with a single entry. | `FileRepositoryHistoryStore.readEntries()` / `record()`. |
| C5 | A `version` field is introduced for the history document (absent = version 1). RH-06 is narrowed to the real gap: case-sensitive de-duplication of `owner/name`. | The stored document has no version; entries are `owner/name`, not URLs. |
| C6 | Stale "token is never persisted" statements in KDoc, comments, spec v3 §8.7 and tests are added to scope. | ADD-004 replaces CRD-1. |
| C7 | ADD-004 is reconciled against its actual text (Section 3.3), including P4.0, Standard 2 and the P0.3 dependency. | `docs/pilot/addendum-register.md`. |
| C8 | Cryptography decision: platform `AndroidKeyStore` + AES-GCM, no new dependency; `EncryptedSharedPreferences` not used. | No crypto dependency in `bbranch/build.gradle.kts`; `security-crypto` is deprecated; ADD-004 allows "or equivalent". |
| C9 | CR-04 corrected: GitHub's API cannot revoke a personal access token. Local deletion plus explicit instruction to revoke on GitHub is the default; remote revocation applies only to credential types that support it. | GitHub platform behaviour. |
| C10 | Added a non-blocking load contract (`currentToken()` performs no I/O) and a "loading" credential state, to avoid a false "no token" on startup. | `currentToken()` is synchronous and called from ViewModels and the client. |
| C11 | Added an "Items not yet verified" section (Section 18) so open facts are not treated as settled. | Several facts require a device or a document not inspected. |

---

## 1. Purpose

This specification defines a safe, durable, and testable correction for two persistence problems reported in Build Branch Setup Wizard, Screen 1:

1. Previously used repositories are no longer available after an application update.
2. The GitHub token is lost after the application is closed, preventing the approved ADD-004 credential-persistence work from being considered installed.

The two problems share a user-facing location but are different engineering concerns. Repository history is non-secret configuration data. A GitHub token is a secret credential and must have a separate storage and lifecycle.

The objective is not merely to retain two input values. It is to establish reliable persistence across ordinary application restarts and in-place upgrades, while preserving credential confidentiality, integrity, revocation, and recoverability.

This work corresponds to ADD-004's proposed work package **P4.0 — Token persistence and security review**, plus a separate repository-history reliability fix.

## 2. Product and architectural principles

The implementation MUST follow these principles:

1. **Durable by design:** data explicitly designated as persistent must survive process death, force-stop, and ordinary in-place application updates.
2. **Separate trust domains:** repository history and credentials MUST NOT share a file, database record, backup policy, or general-purpose preference store.
3. **No credential leakage:** tokens MUST NOT appear in logs, analytics, crash reports, navigation arguments, saved UI state, clipboard content, URLs, command-line arguments, or exported task artifacts.
4. **One credential authority:** the GitHub client and all relevant ViewModels MUST obtain credentials through the existing `GitHubTokenSource` abstraction, backed in production by the secure credential store.
5. **Explicit lifecycle:** load, save, replace, validate, revoke, and delete operations MUST have defined behaviour. Persistence happens only on an explicit user action.
6. **Non-destructive recovery:** malformed, unreadable, or legacy data MUST be preserved for diagnosis or recovery; it MUST NOT silently become an empty store and then be overwritten.
7. **Testable composition:** production dependencies MUST be injected through the Build Branch composition root; tests MUST be able to supply deterministic fakes.
8. **Minimal migration:** existing repository history and supported legacy data MUST be migrated without deleting source data until the new copy is verified.
9. **Compatibility first:** existing constructor signatures, interfaces and the many tests that use `InMemoryGitHubTokenSource` SHOULD keep compiling. New collaborators are added as optional or defaulted parameters where practical.

## 3. Findings motivating the work

Facts in this section were verified against `main` at commit `5fb32d0` unless marked otherwise.

### 3.1 Repository history

`BuildBranchGraph` constructs `FileRepositoryHistoryStore(rootDirectory = File(appContext.filesDir, "bbranch"))`. The history file is `bbranch/repositories/history.json`, a JSON document `{"repositories": [{"repository": "owner/name", "last_used_at_millis": N}, …]}` with a capacity of 20. `docs/pilot/design/migration-inventory.md` (row 7) classifies it as "leave in place". An `InMemoryRepositoryHistoryStore` exists but is not used by the production graph.

The store is therefore not intentionally in-memory, and an ordinary in-place Android update normally preserves `filesDir`. The exact cause of the reported loss cannot be established from source alone and must be reproduced on a device (RH-01).

Verified defects that can make history appear lost or can destroy it:

1. **Silent read failure.** `FileRepositoryHistoryStore.readEntries()` wraps parsing in `runCatching { … }.getOrDefault(emptyList())`. `RepositoryHistoryCodec.fromJson` also returns an empty list for a non-object document. An unreadable file and an empty history are indistinguishable.
2. **Destructive overwrite.** `record()` builds the new list from `readEntries()`. If the file is corrupt, that list is empty, and `writeEntries()` replaces the corrupt file with a one-entry document. The original bytes are lost permanently.
3. **Non-atomic write.** `writeEntries()` uses `file.writeText(...)` directly on the authoritative file. An interruption can leave truncated JSON, which defect 1 then reads as empty and defect 2 then overwrites.
4. **Second masking layer.** `TaskSetupViewModel.refreshLists()` and `lastUsedRepository()` wrap `store.list()` in `runCatching`, converting any failure to an empty list or null. A store that begins reporting errors would still be shown to the user as "no history".
5. **Minor.** `delete()` reads the file twice; de-duplication is case-sensitive although GitHub owner/repository names are case-insensitive.

Other causes to test on a device:

- application ID, signing identity or installation path changed (for example a debug build installed over a release build, which Android treats as a different or incompatible package);
- a build was installed as a different application rather than updated in place;
- initialization, migration, cleanup or reset code removes or replaces the history file;
- the screen reads a different store instance or implementation in the build under test.

### 3.2 GitHub token

`BuildBranchGraph` line 87 constructs `val tokenSource: GitHubTokenSource = InMemoryGitHubTokenSource()` and passes the same instance to `BBranchGitHubClient`, `BuildBranchViewModel` and `TaskSetupViewModel`. `GitHubTokenSource` is defined in `bbranch/.../github/GitHubPort.kt`:

```kotlin
interface GitHubTokenSource {
    fun currentToken(): String?
    fun setToken(token: String?)   // null or blank clears
}
```

`BBranchGitHubClient` reads `tokenSource.currentToken()` per call (line 469). `TaskSetupViewModel` additionally holds `_token: MutableStateFlow<String>` for the input field and calls `tokenSource.setToken(value)` from `onTokenChanged` on **every change of the field**. `BuildBranchViewModel.onTokenChanged` does the same.

This explains why the token disappears when the process is destroyed: a new graph creates a new empty in-memory source.

`SavedStateHandle` is not an appropriate durable credential store and MUST NOT be used for the token. The existing code keeps the token out of it, and that MUST remain true.

### 3.3 ADD-004 reconciliation

`docs/pilot/addendum-register.md` records **ADD-004: Keystore-backed GitHub token (implements D-03 B)** as *Approved*, dated 2026-12-12, applying to §8.4, §8.5, CRD-1 and P4.2. Its content:

- **Replaces CRD-1** with: the token is stored in Keystore-backed private app storage ("Android Keystore / EncryptedSharedPreferences or equivalent"), is independently revocable and rotatable, is never placed in logs, URLs, query strings or command-line arguments, and background reconciliation of authenticated operations is permitted once the token is present.
- **Amends §8.4 / §8.5:** recovery may use the persisted token after process death, subject to the same access controls as foreground use.
- **Proposes work package P4.0** — "Token persistence and security review": deliver Keystore-backed storage, rotation/revocation and the threat-model delta. Exit: security review recorded, CRD-1 satisfied, P4.2 unblocked. **Standard S2 before Phase 7. Depends on P0.3 (threat model) and AUTH for the new package.**

Reconciliation decisions in this specification:

- The platform `AndroidKeyStore` with AES-GCM is the "equivalent" ADD-004 permits (see 5.2).
- "Rotatable" is satisfied by explicit replace (CR-03). "Revocable" is satisfied by local deletion plus a user-facing revoke instruction, and by remote revocation only where the credential type supports it (CR-04).
- "Background reconciliation is permitted once the token is present" is **not implemented here**; it belongs to P4.2. This work only guarantees that a persisted token is available to later work.
- P4.0 depends on P0.3. See Section 18 for the status check required before WP-2.

If any detail here conflicts with the accepted addendum, the addendum governs and this document must be reconciled before coding. The addendum register must be updated only after implementation and acceptance evidence exist.

## 4. Scope

### 4.1 In scope

- Screen 1 repository history loading, recording, deletion, and display, including the ViewModel's handling of history failures.
- Repository history durability and upgrade behaviour.
- Repository history corruption detection, recovery, versioning and case-insensitive de-duplication.
- Secure GitHub token persistence using Android Keystore-backed encryption.
- Token retrieval through `GitHubTokenSource`; explicit save, replace and local deletion.
- Production dependency injection in `BuildBranchGraph`.
- ViewModel and UI lifecycle behaviour for both `TaskSetupViewModel` and `BuildBranchViewModel` wherever they hold or edit the token.
- Updating documentation, KDoc and tests that state the token is never persisted.
- Unit, integration, instrumentation, and upgrade acceptance tests.
- Security and diagnostic requirements.

### 4.2 Out of scope

Unless required by ADD-004 or a separately approved change, this specification does not redesign:

- GitHub authentication scopes or authorization policy;
- GitHub API request/response contracts;
- operator identity and sign-off authorization;
- Build Branch task, contract, artifact, or journal persistence;
- credential-aware parking, resume and background reconciliation (P4.2);
- repository cloning or Git transport;
- unrelated wizard screens or task workflows;
- the overall Build Branch database architecture.

## 5. Target architecture

Screen 1 MUST use two independent persistence services.

```text
Build Branch Setup Wizard — Screen 1
                 |
        TaskSetupViewModel
          /                \
RepositoryHistoryStore   GitHubTokenSource  +  CredentialPersistence
        |                         \               /
 Private app files        PersistentGitHubTokenSource
 (history.json)                      |
                              SecureTokenStore
                                     |
                      Encrypted token blob + AndroidKeyStore key
```

### 5.1 Repository history store

The repository history store remains a non-secret data store at:

`<application filesDir>/bbranch/repositories/history.json`

The existing `RepositoryHistoryStore` interface and `FileRepositoryHistoryStore` SHOULD be retained. Because the current `list()` cannot express failure without throwing, the change MUST be compatible with existing callers and tests. Recommended approach:

- keep `list()`, `record()`, `delete()` source-compatible;
- add a result-returning read, for example `suspend fun load(): RepositoryHistoryLoad`, which distinguishes the states in RH-03;
- have `list()` delegate to `load()` and **throw** a typed store exception for `CORRUPT`, `UNSUPPORTED_VERSION` and `IO_ERROR` instead of returning an empty list, so no caller can mistake failure for emptiness;
- keep `InMemoryRepositoryHistoryStore` for tests, implementing the same contract.

The store MUST:

- preserve the existing maximum of 20 entries unless product requirements explicitly change;
- de-duplicate `owner/name` case-insensitively (RH-06), keeping the casing of the most recent use for display;
- update last-used metadata without creating duplicates;
- support explicit removal (case-insensitive match);
- use atomic writes (temporary sibling file, flush and `fsync`, then atomic replacement);
- distinguish a missing file from an unreadable file, malformed JSON and an unsupported schema;
- never convert a read failure into an empty list;
- refuse to write over a file it could not read, until the original bytes have been preserved;
- preserve the original corrupt or unsupported file before any repair;
- write a `version` field (`"version": 1`); a document without `version` is read as version 1; a higher version is `UNSUPPORTED_VERSION`.

The history MUST store `owner/name` and last-used metadata only. It MUST NOT store GitHub tokens, authorization headers, or other credentials.

### 5.2 Credential store

**Contracts.** `GitHubTokenSource` is preserved unchanged. New contracts (names are indicative and should follow repository conventions):

```kotlin
/** Persistence of the encrypted credential. No plaintext fallback. */
interface SecureTokenStore {
    suspend fun read(): TokenReadResult      // Absent | Present(token) | Unreadable(reason)
    suspend fun write(token: String): TokenWriteResult
    suspend fun delete(): TokenDeleteResult
}

/** Explicit lifecycle of the saved credential, separate from the in-memory token. */
interface CredentialPersistence {
    val status: StateFlow<CredentialStatus>
    suspend fun load()                       // decrypt saved token into memory; sets status
    suspend fun saveCurrent(): TokenWriteResult   // persist the token currently held in memory
    suspend fun forget(): TokenDeleteResult       // local deletion; clears memory too
}
```

`PersistentGitHubTokenSource` implements `GitHubTokenSource` **and** `CredentialPersistence`:

- `setToken(token)` changes the **in-memory** value only. It MUST NOT encrypt, write or touch the Keystore. (Reason: `onTokenChanged` fires on every keystroke in two ViewModels.)
- `currentToken()` returns the in-memory value and MUST NOT perform Keystore, disk or other blocking I/O on the calling thread.
- `load()` reads and decrypts the saved token on an IO dispatcher and publishes it to memory. It MUST NOT overwrite a token the user has typed since the process started.
- `saveCurrent()` encrypts and persists the in-memory token. It is called only from an explicit user action (for example "Save token").
- `forget()` deletes the encrypted record and the Keystore key and clears the in-memory token.
- Until `load()` completes, `status` is `LOADING`. Code that needs a token MUST distinguish `LOADING` from `NO_TOKEN`; a request must not be reported as "no token saved" while loading.

**Cryptography.** The production `SecureTokenStore` MUST:

- use a dedicated `AndroidKeyStore` AES key (256-bit, `GCM`, `NoPadding`, non-exportable, randomized IV);
- encrypt with authenticated encryption (AES-GCM) and bind a fixed additional-authenticated-data label for purpose and record version;
- persist only the record version, IV and ciphertext (with tag) in a dedicated private file, written atomically, separate from the history file and from any general preferences;
- reject tampered, truncated or incompatible records as `Unreadable` without deleting them silently;
- never fall back to plaintext or to a weaker mechanism;
- never replace an unreadable record with an empty one;
- not request user authentication per use (no biometric binding) unless a separate decision is made;
- avoid retaining token strings longer than the process-lifetime cache requires.

**Dependency decision.** Use platform APIs (`java.security.KeyStore`, `javax.crypto.Cipher`), which are available at `minSdk 26`. Do not add `androidx.security:security-crypto` / `EncryptedSharedPreferences`, which is deprecated; ADD-004 permits "or equivalent". No new Gradle dependency is expected. `bbranch` MUST NOT gain a dependency on another Gitana module (its build declares `:task:contract` only); other modules' Keystore code, if any, may inform the design but MUST NOT be imported.

**Memory note (CR-08).** The existing in-memory source already holds the token for the process lifetime; the cache does not widen exposure. Strings cannot be reliably zeroed on the JVM; document the limitation and keep the boundary narrow.

### 5.3 Production composition

`BuildBranchGraph` MUST stop constructing `InMemoryGitHubTokenSource` for production. It MUST construct `PersistentGitHubTokenSource` (using `appContext`, not an Activity context) and inject **the same instance** as `GitHubTokenSource` into:

- `BBranchGitHubClient`;
- `BuildBranchViewModel`;
- `TaskSetupViewModel`;
- any other production component that reads the current credential.

`TaskSetupViewModel` (and `BuildBranchViewModel` if it exposes credential actions) receives the `CredentialPersistence` view of the same instance as a new constructor parameter that **defaults to a no-op/null implementation**, so existing tests and previews continue to compile and behave as today.

The public `tokenSource` property of the graph keeps its type. The graph additionally exposes the credential persistence handle needed by the ViewModels. The graph or the ViewModels trigger `load()` once, on an IO dispatcher, at start-up.

`InMemoryGitHubTokenSource` remains for unit tests, previews and explicitly configured test graphs; it MUST NOT be the production default.

### 5.4 Token editing versus saving

The field contents (typed token) and the saved token are different things:

- typing updates the in-memory token (as today);
- "Save token" calls `saveCurrent()`;
- "Remove saved token" calls `forget()` after confirmation;
- the screen shows credential **status**, never the stored value; the input field MUST NOT be pre-filled with the decrypted token (show a "saved" indicator and a "replace" action instead);
- the `_token` field state remains outside `SavedStateHandle`, as today.

If product chooses retention-by-default, the UI MUST say so plainly and still offer removal. That decision is open (Section 18) and the default in this specification is **explicit save**.

## 6. Repository history remediation requirements

### RH-01 — Establish the actual loss mechanism

Before changing storage formats, reproduce the reported update sequence and capture evidence:

1. Install the current app.
2. Add at least two repositories to history.
3. Confirm the history file exists and contains the expected records.
4. Record application ID, version code/name, signing certificate identity, and resolved files directory.
5. Install the next build as an in-place update without clearing application data.
6. Confirm whether the file remains, whether its bytes changed, and whether the UI reads it.
7. Repeat with process termination and ordinary restart.
8. Repeat with a clean install as a control.
9. Compare the `applicationId` and signing configuration of the builds used (debug versus release, variants and suffixes).

The investigation MUST distinguish an in-place update from uninstall/reinstall, clear-data, package-identity change, or signature change. Keep the original `history.json` bytes from any device where history appears lost; do not clean it up.

### RH-02 — Storage path stability

The production storage path MUST remain stable across ordinary releases. Any intentional path change MUST include a one-time, idempotent migration from the previous path, verified before the migration is marked complete.

### RH-03 — Safe parsing

The read API MUST distinguish at least `NOT_FOUND`, `SUCCESS`, `CORRUPT`, `UNSUPPORTED_VERSION` and `IO_ERROR`. These states MUST NOT be collapsed into an empty list, in the store **or** in the ViewModel (see Section 8).

### RH-04 — Atomic persistence

History writes MUST NOT leave partially written JSON as the authoritative file. Write a temporary sibling file, flush and sync it, then replace atomically. A failed replacement MUST NOT remove the last known-good file.

### RH-05 — Recovery and migration

When history is corrupt or unsupported:

- preserve the original bytes under a clearly named recovery file (for example `history.json.corrupt-<timestamp>`), written before any other change;
- report a recoverable issue;
- do not overwrite the source with an empty list; `record()` on an unreadable file MUST NOT proceed until the original is preserved, and then writes a new document without deleting the preserved copy;
- attempt migration only when the source schema is recognized;
- record migration completion only after successful validation.

### RH-06 — Repository identity (narrowed)

The history stores `owner/name`, taken from the draft's parsed repository reference, not URLs. The identity rule is:

- trim surrounding whitespace; ignore blank values;
- compare `owner/name` **case-insensitively** (GitHub treats these names as case-insensitive);
- keep the display casing of the most recent use;
- merge existing case-variant duplicates on the next write (non-destructively, with the original preserved until the new document is validated).

URL forms (`https`/`http`, `.git` suffix, trailing slash, SSH remotes) are **not** accepted by this store today. They are out of scope unless a URL input is added; if one is, an identity rule and tests MUST be approved first. Do not add aggressive normalization without documented rules and tests.

## 7. Credential persistence and lifecycle requirements

### CR-01 — Secure save

When the user chooses to save a token that is present in the field, the application MUST encrypt and persist it through `SecureTokenStore`. Typing or `setToken` alone MUST NOT persist anything. The UI MUST make retention status clear.

### CR-02 — Secure retrieval

On a fresh process, the production source MUST load and decrypt the saved token via `load()` and then serve it through `currentToken()`. The token MUST NOT be copied into `SavedStateHandle`, navigation arguments, persisted UI state, repository history, or the input field.

### CR-03 — Replace token

Saving a replacement MUST be atomic from the application's perspective: write the new record to a temporary file, then replace. A failed replacement MUST NOT destroy a previously valid stored credential. The in-memory token changes only after the write succeeds, or the UI clearly shows that the saved and active tokens differ.

### CR-04 — Delete and revoke (corrected)

The application MUST distinguish local deletion from remote revocation.

- **Delete locally:** remove the encrypted record, delete the dedicated Keystore key, clear the in-memory token.
- **Revoke remotely:** GitHub's API does not allow revoking a personal access token. The user revokes such a token in GitHub's settings. The UI MUST say so near the remove action. Remote revocation MAY be implemented only for credential types GitHub allows an application to revoke, and only through a separately approved design (it needs client credentials).

UI text MUST NOT imply that local deletion revokes the token.

### CR-05 — Invalid or expired token

A GitHub authentication failure MUST be surfaced as an authentication state, not as a generic network failure. The application MUST NOT retry an invalid credential indefinitely and SHOULD preserve the credential until the user replaces or removes it. Whether `BBranchGitHubClient`'s existing error model already separates authentication from connectivity failures MUST be checked in WP-0 (Section 18).

### CR-06 — Keystore invalidation

If the Keystore key is unavailable or invalidated, or the record fails authentication, the application MUST report that the saved credential can no longer be accessed, offer replacement, never fall back to plaintext, and clean up the unusable record only through an explicit, auditable action.

### CR-07 — No secret leakage

The token MUST NOT be included in logs or exception messages, analytics or crash breadcrumbs, task contracts, prompts, exit reports, patches, repository history, clipboard or share intents, URLs, query strings, command-line arguments, `SavedStateHandle`, `rememberSaveable`, or snapshots. `toString()` of every new class holding a token MUST be redacted, as `InMemoryGitHubTokenSource` does. Tests MUST use synthetic tokens and assert they do not appear in captured logs or non-secret stores.

### CR-08 — Memory exposure

Keep the credential boundary narrow, avoid extra copies, and document that JVM strings cannot be zeroed (see 5.2).

### CR-09 — Threading and load race

`currentToken()` MUST NOT block on I/O. Before `load()` completes, requests that require a token MUST wait for the load or fail with a "credential loading" condition, never with "no token saved". `load()` MUST NOT overwrite a token the user typed in the meantime.

### CR-10 — Backup exclusion

The credential file MUST be excluded from Android backup and device transfer in the host application's `backup_rules.xml` and `data_extraction_rules.xml`, even though the manifest sets `allowBackup="false"` (defense in depth). Changes to the host application's files are outside the module and MUST follow `bbranch/docs/integration/` practice.

## 8. Screen 1 behaviour

Screen 1 MUST support the following:

1. On entry, load repository history independently of credential loading.
2. Show previously used repositories when the history load succeeds.
3. If the history file is missing on first run, show the normal empty state.
4. If history is corrupt, unsupported or unreadable, show a recoverable warning and do **not** present it as "no history". UI state MUST carry a history status (for example `OK`, `EMPTY`, `CORRUPT`, `UNSUPPORTED`, `IO_ERROR`) separate from the list. `refreshLists()` and `lastUsedRepository()` MUST NOT use `getOrDefault(emptyList())` for history.
5. Record a repository when it is successfully used (existing `recordRepository` behaviour; failures keep reporting `HISTORY_NOT_SAVED`).
6. Allow removal of an individual entry (existing `onHistoryEntryDeleted`).
7. Load the saved token at start-up without displaying it.
8. Indicate whether a credential is saved, loading, unreadable or rejected, without showing the token.
9. Allow the user to enter or replace the token and to save it explicitly.
10. Provide a deliberate remove-saved-token action with confirmation and the wording required by CR-04.
11. Keep token input masked by default.
12. Never block history display because of credential problems, or vice versa.

Credential states the screen MUST distinguish: `LOADING`; `NO_SAVED_TOKEN`; `SAVED_AVAILABLE`; `UNREADABLE` (Keystore key invalidated or record failed authentication); `REJECTED_BY_GITHUB`; `SAVING`; `DELETING`.

If `BuildBranchViewModel` exposes the token field, it MUST receive the same explicit-save semantics or remain memory-only; it MUST NOT be left persisting on every keystroke.

## 9. Migration and compatibility

### 9.1 Repository history

Preserve `bbranch/repositories/history.json` in place unless RH-01 proves another location was used. Existing files without `version` are read as version 1 and are rewritten with `version` only on the next successful write. If a prior release used a different known location, apply the one-time migration properties: idempotent, non-destructive, source preserved until the destination is verified, destination validated before a marker is written, interrupted migration safely retryable, duplicates merged by the RH-06 rule, malformed source retained and reported.

### 9.2 Token migration

Do not recover a token from `SavedStateHandle`, logs, backups or other unsafe sources. No earlier release persisted the token (verified: the production source is in-memory), so there is nothing to migrate: the user enters the token once. Any other credential storage discovered later MUST be assessed before migration; plaintext credentials MUST NOT be copied forward without an approved secure migration design.

### 9.3 Upgrade safety

An in-place upgrade MUST preserve the application ID, signing identity and internal storage identity. Intentional changes require an explicit continuity plan. Keystore keys survive an in-place update with the same package and signing identity, subject to device security changes.

## 10. Error handling and diagnostics

Errors MUST be actionable but MUST NOT reveal secrets.

| Area | Condition | Expected handling |
|---|---|---|
| History | File absent | Normal first-run empty state |
| History | Malformed JSON | Preserve original; show recoverable corruption warning; do not overwrite with empty |
| History | Unsupported version | Preserve original; request a supported build |
| History | Read/write I/O failure | Report storage problem; keep last known-good data |
| Credential | Not yet loaded | Show `LOADING`; do not report "no token" |
| Credential | No saved token | Prompt for a token when needed |
| Credential | Keystore key missing/invalidated | Require re-entry; no insecure fallback |
| Credential | Authentication-tag failure | Treat as unusable/tampered; keep safe diagnostic metadata only |
| Credential | GitHub rejects token | Authentication-failed state; offer replace/remove |
| Credential | Network unavailable | Preserve credential; report connectivity failure |

Diagnostics MAY include error category, operation, app version and non-sensitive correlation IDs. They MUST NOT include token contents, ciphertext, IV, authorization headers or sensitive repository URL components.

## 11. Implementation work packages

### WP-0 — Baseline and reproduction

Deliverables:
- source inventory (largely done in this revision; confirm against the target commit);
- device reproduction notes for the update-related history loss (RH-01), with preserved file bytes;
- confirmed application ID, signing identity and storage path across tested builds;
- current test coverage and dependency inventory;
- status of P0.3 and of AUTH for the new package; reconciliation with the accepted ADD-004 text;
- confirmation of the client's authentication-versus-connectivity error mapping;
- review of `bbranch/AGENTS.md` and the Coding Standards for the stage and standard of each new file (ADD-004 requires Standard 2 for the credential work).

Exit criteria: history-loss mechanism reproduced or narrowed to a documented set of causes; production token lifecycle confirmed; no source data deleted during investigation.

### WP-1 — Repository history reliability

Deliverables:
- result model and typed exceptions for history reads (RH-03);
- atomic writes (RH-04);
- corruption preservation and refusal to overwrite unreadable data (RH-05);
- `version` field and `UNSUPPORTED_VERSION` handling;
- case-insensitive identity (RH-06) with merge-on-write;
- ViewModel changes so history failures are shown (Section 8, item 4) and a history-status field in UI state;
- migration only if an actual legacy path is identified;
- tests, extending `RepositoryHistoryStoreTest` and `TaskSetupViewModelTest`.

Exit criteria: history survives process death and in-place update; malformed data is never replaced by an empty history; first-run behaviour unchanged; existing file format remains readable.

### WP-2 — ADD-004 / P4.0 secure credential persistence

Deliverables:
- reviewed secure token-store design and threat-model delta (depends on P0.3);
- `SecureTokenStore` with AndroidKeyStore AES-GCM implementation;
- `PersistentGitHubTokenSource` (memory-only `setToken`, explicit `saveCurrent`/`forget`, non-blocking `currentToken`, `load`, status flow);
- `BuildBranchGraph` wiring with the same instance shared by the client and both ViewModels;
- ViewModel and UI changes for credential status, explicit save, remove with confirmation, and unreadable/rejected states;
- host `backup_rules.xml` / `data_extraction_rules.xml` exclusion (CR-10) through the integration documents;
- documentation, KDoc and comment updates removing "never persisted" statements, including `GitHubPort.kt`, `TaskSetupViewModel.kt`, spec v3 §8.7 and CRD-1 references (C6);
- tests, including fakes for `SecureTokenStore`.

Exit criteria: token survives process death and in-place update; encrypted at rest; no plaintext fallback; typing alone persists nothing; deletion and replacement work; invalidated keys and authentication rejection handled safely; all production requests use the shared source; security review recorded.

### WP-3 — Integrated acceptance and release

Deliverables: end-to-end instrumentation tests; upgrade test report from a physical device or representative emulator; security test report; updated setup documentation and addendum implementation status; release notes identifying the one-time token re-entry.

Exit criteria: all acceptance criteria in Section 12 pass; ADD-004 status accurately recorded; no unresolved critical or high security findings.

## 12. Acceptance criteria

### Repository history

- [ ] A repository added to history remains after normal app closure and relaunch.
- [ ] A repository added to history remains after process termination and relaunch.
- [ ] Existing history remains after an in-place update with the same application ID and signing identity.
- [ ] The history is loaded from `bbranch/repositories/history.json`.
- [ ] The maximum of 20 entries and most-recent-first ordering are enforced.
- [ ] `Owner/Repo` and `owner/repo` are treated as one entry.
- [ ] Removing one entry persists across relaunch.
- [ ] A missing history file produces the normal first-run empty state.
- [ ] Malformed or unsupported history is preserved and reported, and `record()` does not overwrite it with an empty-based document.
- [ ] The UI shows a warning (not an empty state) when history cannot be read.
- [ ] Interrupted writes do not destroy the last known-good history.
- [ ] A pre-existing file without a `version` field is read correctly.

### GitHub credential

- [ ] A token saved through Screen 1 is available after normal closure and relaunch.
- [ ] A saved token is available after process termination and relaunch.
- [ ] A saved token remains available after an in-place update, subject to Keystore continuity.
- [ ] Typing in the token field alone does not write to storage.
- [ ] The production graph does not use `InMemoryGitHubTokenSource`.
- [ ] The client, `TaskSetupViewModel` and `BuildBranchViewModel` use the same production source instance.
- [ ] The token is encrypted at rest with a non-exportable Keystore key (AES-GCM).
- [ ] No plaintext token is written to preferences, history files, saved state, logs or task artifacts.
- [ ] Replacing a token makes the new token active; a failed replacement leaves the previous saved token intact.
- [ ] Local deletion removes the record and key and prevents later retrieval.
- [ ] UI wording does not claim local deletion revokes the token on GitHub.
- [ ] Keystore invalidation or tampered data produces a safe re-entry path with no plaintext fallback.
- [ ] GitHub authentication rejection is distinguishable from connectivity failure.
- [ ] `currentToken()` performs no blocking I/O; a request issued before `load()` completes is not reported as "no token".
- [ ] A token typed before `load()` completes is not overwritten by the loaded one.
- [ ] The credential file is excluded from backup and device-transfer rules.

### Integrated behaviour

- [ ] Repository history remains available when no token is saved.
- [ ] Credential failure does not erase history.
- [ ] History failure does not expose or corrupt the credential.
- [ ] A fresh install behaves correctly with neither history nor credential.
- [ ] Upgrade tests distinguish in-place update from uninstall/reinstall and clear-data.
- [ ] Existing tests that use `InMemoryGitHubTokenSource` still pass without modification, apart from tests that assert the old "never persisted" statements.

## 13. Required test matrix

| Scenario | Repository history | GitHub credential |
|---|---|---|
| Fresh install | Empty state | No saved token |
| Add repository / save token | Entry persisted | Encrypted token persisted |
| Type a token without saving | Unaffected | Nothing written |
| Normal app close and relaunch | Restored | Loaded and available |
| Process killed and relaunched | Restored | Loaded and available |
| Request issued before load completes | Unaffected | Waits or reports "loading", not "no token" |
| In-place app update | Preserved | Decryptable and loaded |
| App data cleared | Lost by Android design | Lost by Android design |
| Uninstall/reinstall | Normally lost unless backed up | Normally lost; never rely on backup |
| History file malformed | Preserved, reported, not overwritten | Unaffected |
| History write interrupted | Last known-good copy retained | Unaffected |
| Case-variant repository names | One entry | Unaffected |
| Keystore key invalidated | Unaffected | Safe re-entry required |
| Ciphertext tampered | Unaffected | `UNREADABLE`, no silent deletion |
| Token rejected by GitHub | Unaffected | Authentication error; replace/remove option |
| Replacement write fails | Unaffected | Previous saved token intact |
| Token deleted locally | Unaffected | Not retrievable; key removed |

Uninstall/reinstall and clear-data are not in-place updates. The product MUST NOT promise retention across them unless a separately designed, security-approved backup/restore mechanism exists. GitHub credentials MUST NOT be included in backup.

## 14. Security review checklist

- [ ] Keystore key generation: purpose, mode, padding, size, non-exportability, no per-use authentication requirement unless decided.
- [ ] Authenticated encryption, fresh IV per write, AAD label and record version.
- [ ] Ciphertext integrity verification and tamper response.
- [ ] No plaintext persistence or fallback.
- [ ] No token in logs, analytics, crash reports, clipboard, intents, exported files or `toString()` output.
- [ ] No token in `SavedStateHandle` or serialized UI state; the input field is never pre-filled from storage.
- [ ] Credential deletion and key lifecycle are correct.
- [ ] Backup and device-transfer rules exclude credentials.
- [ ] Update behaviour tested with the same signing identity.
- [ ] Error messages and diagnostics contain no secrets.
- [ ] Token scope and authorization policy unchanged.
- [ ] Threat-model delta and residual risks documented and recorded under P4.0.

## 15. Source areas to change (verified paths)

Paths are relative to `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/` unless noted. Revalidate against the target commit before coding.

| Source area | Expected action |
|---|---|
| `di/BuildBranchGraph.kt` | Replace line-87 in-memory source with `PersistentGitHubTokenSource`; share the instance; expose credential persistence; trigger `load()` |
| `github/GitHubPort.kt` | Keep `GitHubTokenSource` unchanged; update KDoc that says the token is never persisted; keep `InMemoryGitHubTokenSource` for tests |
| new files in `github/` (or a `credential/` package) | `SecureTokenStore`, Keystore implementation, `PersistentGitHubTokenSource`, status and result types |
| `github/BBranchGitHubClient.kt` | No functional change expected (reads `currentToken()` at line 469); confirm auth-versus-network error mapping |
| `setup/RepositoryHistoryStore.kt` | Result model, typed errors, atomic write, preservation, `version`, case-insensitive identity |
| `setup/TaskSetupViewModel.kt` | Credential status and explicit save/forget actions; history-status field; remove `getOrDefault(emptyList())` for history; update "never persisted" comments |
| `ui/BuildBranchViewModel.kt` | Same explicit-save semantics or memory-only; no per-keystroke persistence |
| `setup/steps/RepositoryStep.kt`, `setup/TaskSetupScreen.kt` (and the Build Branch screen if it shows the token) | Credential status, save/replace/remove, history warning, CR-04 wording |
| `bbranch/build.gradle.kts` | No new dependency expected |
| Host `app` module `backup_rules.xml`, `data_extraction_rules.xml` | Exclude the credential file (via `bbranch/docs/integration/`) |
| Tests under `src/test/.../setup`, `.../ui`, `.../github`, `.../di` | New unit and instrumentation tests; adjust assertions of the old "never persisted" behaviour |
| `docs/pilot/addendum-register.md`, `docs/pilot/implementation-plan.md` (P4.0), spec v3 §8.7 / CRD-1 | Update status only after implementation and acceptance evidence exist |

Do not make unrelated changes to other wizard screens or task execution workflows.

## 16. Non-goals and prohibited shortcuts

The implementation MUST NOT:

- store a GitHub token in the repository history JSON;
- store the token in ordinary `SharedPreferences` or plaintext DataStore;
- use `EncryptedSharedPreferences` as a substitute for the reviewed design without a new decision;
- persist from `setToken` or on every change of the token field;
- treat `SavedStateHandle` as durable secret storage;
- retain `InMemoryGitHubTokenSource` as the production default;
- silently catch history errors and return an empty collection, in the store or in the ViewModel;
- delete or overwrite a corrupt or legacy history file before it is preserved;
- use Android backup as an implicit credential recovery mechanism;
- log tokens or authorization headers for debugging;
- claim that local deletion revokes a GitHub token;
- broaden GitHub token scopes as a side effect;
- add a dependency from `bbranch` on another Gitana module;
- change application identity or signing configuration without an explicit upgrade plan.

## 17. Definition of done

1. The history-loss mechanism is identified and addressed, or the remaining platform-specific cause is documented.
2. History survives process death and a verified in-place update.
3. History corruption and migration failures are visible, non-destructive and recoverable, and no code path overwrites an unreadable file with an empty one.
4. ADD-004 is implemented in the production composition graph.
5. Tokens are encrypted at rest with Android Keystore-backed AES-GCM.
6. Save, load, replace, delete and failure handling pass tests; typing alone persists nothing.
7. No credential leakage is found in the security review.
8. The physical-device upgrade and lifecycle report is attached to the implementation record.
9. The addendum register distinguishes approved, implemented, tested and accepted status; P4.0's exit (security review recorded, CRD-1 satisfied) is evidenced.
10. Documentation, KDoc and release notes no longer say the token is never persisted, and explain the one-time token re-entry for users upgrading from the memory-only release.

## 18. Items not yet verified (to close in WP-0)

| Item | Why it matters | How to close |
|---|---|---|
| Actual cause of history loss on update | Source shows no intentional in-memory use; cause may be package identity, signing, or corruption | RH-01 device reproduction; compare `applicationId` and signing of debug/release builds |
| Status of P0.3 (threat model) and AUTH | P4.0 depends on them; no `threat-model.md` is present under `docs/pilot/design/` on `main` | Check `plan-completion-register.md` and `implementation-plan.md` |
| `BBranchGitHubClient` error mapping | CR-05 needs auth failures separated from connectivity failures | Read the client's error model and tests |
| Contents of host `backup_rules.xml` / `data_extraction_rules.xml` | CR-10 | Read the files in the `app` module |
| `bbranch/AGENTS.md` and Coding Standards | Standard and stage of each new file (ADD-004: Standard 2) | Read and classify |
| Existing tests asserting "never persisted" | Scope of test updates (C6) | Search tests for token-persistence assertions |
| Product decision: explicit save versus retention by default | Drives UI copy and defaults (this draft assumes explicit save) | Owner decision |
| Product decision: remote revocation | Personal access tokens cannot be revoked by API; other credential types need client credentials | Owner decision; separate design if wanted |
| Whether `BuildBranchViewModel`'s screen is part of the shipped flow | Determines UI work for its token field | Check host integration docs |
| Whether other Keystore code in the repository should inform the design | Possible reuse of patterns only, not dependencies | Review those files |

## Appendix A — Recommended implementation order

1. Reproduce and diagnose the history loss (WP-0), preserving evidence.
2. Implement history result model, atomic persistence, preservation and ViewModel status (WP-1).
3. Implement and review the secure token store and `PersistentGitHubTokenSource` (WP-2).
4. Wire the shared instance into `BuildBranchGraph`; add credential state and explicit save/remove to Screen 1.
5. Update documentation, KDoc, comments and affected tests; add backup exclusions.
6. Run unit and integration tests.
7. Run process-death and in-place-upgrade tests on Android.
8. Complete the security review and update the register with evidence.

## Appendix B — User-visible upgrade expectation

Users upgrading from a release that held the token only in memory will need to enter it once after installing the release containing ADD-004, and press the explicit save action. After that, the token should remain available across closure, process termination and compatible in-place updates, unless the user removes it or Android Keystore makes the key unavailable. Removing the saved token on the device does not revoke it on GitHub; users revoke personal access tokens in their GitHub settings.

## Appendix C — Evidence and implementation references

Repository: `https://github.com/inscope-xlabs/gitana` (verified at commit `5fb32d0ed8eac55ffeab0ef598f929abd432f391`)

Documents and sources consulted:
- `bbranch/README.md`
- `bbranch/docs/pilot/addendum-register.md` (ADD-004)
- `bbranch/docs/pilot/design/migration-inventory.md` (row 7: history store)
- `bbranch/docs/pilot/implementation-plan.md` (P4.0, P4.2)
- `bbranch/build.gradle.kts`
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/di/BuildBranchGraph.kt`
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/github/GitHubPort.kt` (`GitHubTokenSource`, `InMemoryGitHubTokenSource`)
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/github/BBranchGitHubClient.kt`
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/setup/RepositoryHistoryStore.kt`
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/setup/TaskSetupViewModel.kt`
- `bbranch/src/main/kotlin/com/inscopexlabs/gitana/bbranch/ui/BuildBranchViewModel.kt`
- `app/src/main/AndroidManifest.xml` (`allowBackup="false"`)

**Review note:** This is an architecture and remediation specification. It is not a claim that the repository has been modified. Before implementation, revalidate paths, interfaces, the current `main` commit and ADD-004's accepted wording, and close the items in Section 18.
