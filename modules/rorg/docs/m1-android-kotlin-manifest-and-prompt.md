# RORG Milestone 1 — Android Kotlin File Manifest & Class C Agent Prompt

**Status:** Ready for Class C handoff (Phase 1 accepted `v1.0.0` baseline; Phase 2 unblocked under `D-RORG-01` A)  
**Date:** 2026-12-25  
**Target module:** `:rorg` (`rorg/`, Android library module mirroring `:bbranch`)  
**Package root:** `com.inscopexlabs.gitana.rorg`  
**Target standard:** **Standard 1 — Functional Correctness** (Stages 1 → 2 → 3, **all in one pass**) per [`docs/Coding Standards.md`](../../../docs/Coding%20Standards.md)  
**Agent class / mode / route:** Class C (Text-only), **Author** mode, via `RORG-PASTE` ([`docs/agent-classes-and-routes.md`](../../../docs/agent-classes-and-routes.md))

---

## 1. Milestone 1 Scope Boundary

In [`rorg-v1.md`](../rorg-v1.md) §6, **Milestone 1 (Foundation)** spans Phases 1–3:

| Phase | Runtime | Status | Included in This Android Kotlin Manifest? |
|---|---|---|---|
| **Phase 1** — Architecture & Contracts | Docs (`modules/rorg/docs/`) | `Done` (v1.0.0) | Reference inputs only |
| **Phase 2** — GitHub Credential Vault (+ Cloudflare token namespace, `D-RORG-06`) | **Android Kotlin (`:rorg`)** | `Not started` | **Yes — 21 files below** (`P2.1`–`P2.4` + shared P1 contract types) |
| **Phase 3** — RORG Gateway Core | Cloudflare Workers (TS/JS, `rorg/worker/`) | `Not started` | **No — non-Android.** Needs a separate Worker manifest. |

**Also explicitly excluded from this manifest:**
- Phase 4 installation/deployment orchestration screens (Milestone 2)
- Phase 5 gateway provisioning/registration HTTP client (Milestone 2)
- Phase 6–8 task grants, Build Branch/GitBridge integration, agent delivery (Milestone 3; snapshots deferred per `D-RORG-03` B / `ADD-RORG-002`)
- Edits to existing host-app files (`settings.gradle.kts`, `app/build.gradle.kts`, `BridgeGraph.kt`, `BridgeNavHost.kt`) — listed separately in §5 as integrating-agent notes
- Standard 2 Stage 5 unit tests (`P2.5`) — listed separately in §6 so Standard 1 stage-gate discipline stays intact

---

## 2. Authoritative Reference URLs (Attach / Paste for Class C Agent)

> **Class C constraint:** A Class C agent has **no outbound network access** and cannot open URLs directly. The URLs below are for the operator (or `RORG-PASTE` handoff) to locate and paste/attach the authoritative source content. Replace `<COMMIT_SHA>` with the commit hash on `main` that contains the Phase 1 `v1.0.0` documents (previous recorded base commit before Phase 1 closeout: `7f9960135d0108d4baa778fa38fdc174de702597`).

### 2.1 Repository Documents (`inscope-xlabs/gitana`)

| Reference | Repository Path | GitHub URL (`main` — pin `<COMMIT_SHA>` for handoff) | Why Required |
|---|---|---|---|
| Coding Standards | `docs/Coding Standards.md` | https://github.com/inscope-xlabs/gitana/blob/main/docs/Coding%20Standards.md | Defines Standard 1 Stages 1–3, modes and stage-gate rules |
| RORG Plan (v1.0.0) | `modules/rorg/rorg-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/rorg-v1.md | Phase 2 tasks, security requirements, scope exclusions |
| P1.1 Architecture (v1.0.0) | `modules/rorg/docs/rorg-architecture-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-architecture-v1.md | Canonical repo ID, SHA pinning, path normalization, `RIR-013` |
| P1.2 API Contract (v1.0.0) | `modules/rorg/docs/rorg-api-contract-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-api-contract-v1.md | Standardized error codes, headers, GitHub GET allowlist |
| P1.3 Credential & Auth Model (v1.0.0) | `modules/rorg/docs/rorg-credential-and-authorization-model-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-credential-and-authorization-model-v1.md | Credential record model, Keystore AAD, fail-closed gate & `RIR-006` probes |
| P1.4 Installation & Provisioning (v1.0.0) | `modules/rorg/docs/rorg-installation-and-provisioning-contract-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-installation-and-provisioning-contract-v1.md | Cloudflare min scopes & local-revoke semantics (`RIR-011`) |
| P1.5 Threat Model (v1.0.0) | `modules/rorg/docs/rorg-threat-model-v1.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/rorg-threat-model-v1.md | Security invariants & threats `T-04`, `T-07`, `T-09`, `T-18` |
| Decision Register | `modules/rorg/docs/decision-register.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/decision-register.md | `D-RORG-01`..`12` |
| Addendum Register | `modules/rorg/docs/addendum-register.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/addendum-register.md | `ADD-RORG-001`, `ADD-RORG-002` (govern over plan where different) |
| Issues Register | `modules/rorg/docs/issues-register.md` | https://github.com/inscope-xlabs/gitana/blob/main/modules/rorg/docs/issues-register.md | Open blockers `RIR-006`, `RIR-009`, `RIR-013` |
| Agent Classes & Routes | `docs/agent-classes-and-routes.md` | https://github.com/inscope-xlabs/gitana/blob/main/docs/agent-classes-and-routes.md | Class C / `RORG-PASTE` rules |
| Version Catalog | `gradle/libs.versions.toml` | https://github.com/inscope-xlabs/gitana/blob/main/gradle/libs.versions.toml | Exact pinned versions (`agp 9.1.1`, `kotlin 2.4.21`, `okhttp 5.4.0`, etc.) |
| Module Pattern Ref | `bbranch/build.gradle.kts` | https://github.com/inscope-xlabs/gitana/blob/main/bbranch/build.gradle.kts | Android library module convention (`compileSdk 36.1`, `minSdk 26`, JVM 11) |
| Vault Pattern Ref (do NOT reuse unchanged — lacks AAD) | `bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/CipherBlobStore.kt` | https://github.com/inscope-xlabs/gitana/blob/main/bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/CipherBlobStore.kt | Atomic `.tmp` rename, randomized IV, fail-closed tamper delete |
| Secret Buffer Pattern Ref | `bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/SecretBuffer.kt` | https://github.com/inscope-xlabs/gitana/blob/main/bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/SecretBuffer.kt | `use`/`wipe`/`constantTimeEquals` pattern |
| Keystore Pattern Ref | `bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/KeystoreKeyProvider.kt` | https://github.com/inscope-xlabs/gitana/blob/main/bridge/vault/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/vault/KeystoreKeyProvider.kt | `KeyGenParameterSpec` AES-256-GCM pattern |

*Raw URL template once pinned:* `https://raw.githubusercontent.com/inscope-xlabs/gitana/<COMMIT_SHA>/<repo-relative-path>`

### 2.2 External Platform & API Documentation URLs

| Topic | URL | Used For |
|---|---|---|
| Android Keystore System | https://developer.android.com/privacy-and-security/keystore | Non-exportable AES-256-GCM key, StrongBox/TEE |
| `KeyGenParameterSpec.Builder` | https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder | `PURPOSE_ENCRYPT \| PURPOSE_DECRYPT`, `BLOCK_MODE_GCM`, `setRandomizedEncryptionRequired(true)` |
| `javax.crypto.Cipher` (`updateAAD`) | https://developer.android.com/reference/javax/crypto/Cipher | AES-GCM Additional Authenticated Data binding (`P1.3` §2.2) |
| `Context.getNoBackupFilesDir()` | https://developer.android.com/reference/android/content/Context#getNoBackupFilesDir() | Private storage excluded from Android backup & device transfer |
| Lifecycle-aware StateFlow collection | https://developer.android.com/topic/libraries/architecture/coroutines | `collectAsStateWithLifecycle` (Standard 1, Stage 2) |
| `SavedStateHandle` | https://developer.android.com/topic/libraries/architecture/viewmodel/viewmodel-savedstate | Process-death survival (Standard 1, Stage 3) |
| Compose Material 3 Accessibility | https://developer.android.com/develop/ui/compose/accessibility | ≥ 48 dp touch targets, `contentDescription`, semantics |
| OkHttp 5.x (pinned `5.4.0`) | https://square.github.io/okhttp/ | TLS 1.2+ HTTP client, timeouts, error handling |
| GitHub Fine-Grained PATs | https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens | Fine-grained `github_pat_` format & least-privilege guidance |
| GitHub REST: Repositories | https://docs.github.com/en/rest/repos/repos | Stage 2 `GET /repos/{owner}/{repo}` canonical match |
| GitHub REST: Branches | https://docs.github.com/en/rest/branches/branches | Stage 3 `GET /repos/{owner}/{repo}/branches?per_page=1` |
| GitHub REST: Rate Limits | https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api | `403`/`429` rate-limit detection & `RIR-013` |
| GitHub Community: PAT permission query limitation | https://github.com/orgs/community/discussions/156115 | Why read-only cannot be proven by query (`RIR-006`) |
| Cloudflare API Tokens | https://developers.cloudflare.com/fundamentals/api/get-started/create-token/ | Scoped token verification & dashboard revoke URL (`RIR-011`) |
| Cloudflare Workers Limits | https://developers.cloudflare.com/workers/platform/limits/ | Free-tier context (`10 ms CPU` / `50 subrequests`, `RIR-008`) |

---

## 3. Milestone 1 Android Kotlin File Manifest (21 New Files)

> **Important naming note:** If the owner prefers Gradle path `:modules:rorg` instead of `:rorg`, change only the root folder prefix; package `com.inscopexlabs.gitana.rorg` remains unchanged. Standard repo convention (`:bbranch`, `:gitclient`, `:bridge:*`, `:task:contract`) uses top-level `:rorg`.

### Group A — Module Scaffold & Resources (3 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 1 | `required` | `rorg/build.gradle.kts` | Android library module (`namespace = "com.inscopexlabs.gitana.rorg"`, `compileSdk 36.1`, `minSdk 26`, JVM 11, Compose enabled, deps from `libs.versions.toml` only) | Repo convention (`:bbranch`) |
| 2 | `required` | `rorg/src/main/AndroidManifest.xml` | Library manifest; no `<application>`, `<activity>`, or launcher entry; no extra permissions (`INTERNET` comes from host app) | Repo convention (`:bbranch`, `:bridge:vault`) |
| 3 | `required` | `rorg/src/main/res/values/strings.xml` | Externalized UI strings for Credential Vault, validation errors, `RIR-006` probe-limit warning/attestation, and `RIR-011` Cloudflare dashboard revoke guidance | `P1.3` §4, `P1.4` §2.2, `Coding Standards.md` |

### Group B — Shared Canonical Contract Models (4 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 4 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CanonicalRepoId.kt` | Normalized `provider` (`"github"`), `owner`, `repo`, `canonicalId` (`github:<owner>/<repo>`), regex validation, immutability | `P1.1` §6.1, `P2.2` |
| 5 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CommitSha.kt` | Immutable lowercase 40-hex commit SHA value type & strict parser | `P1.1` §6.2 |
| 6 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CanonicalPath.kt` | Path normalizer (rejects `%2f`, `%5c`, `\`, NUL, control chars, `.`, `..`, leading/trailing `/`, len > 1024, depth > 32) & segment-boundary prefix matcher | `P1.1` §6.3 |
| 7 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/RorgError.kt` | `RorgErrorCode` enum (matching `P1.2` §5), `RorgError`, sanitized `RorgException` (never embeds PATs/tokens/raw upstream bodies) | `P1.2` §5 |

### Group C — Credential Vault Domain & Repository (5 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 8 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialModels.kt` | `CredentialNamespace` (`GITHUB_PAT`, `CLOUDFLARE_API_TOKEN`, `GATEWAY_CONTROL_KEY`), `GitHubCredentialRecord`, `CloudflareCredentialRecord`, `CredentialStatus`, `ProbeStatus`, `RorgTokenType` (`FINE_GRAINED_PAT` only) | `P1.3` §1–§2.1, `P2.2`, `D-RORG-02`, `D-RORG-06` |
| 9 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/RorgSecretBuffer.kt` | Managed-lifetime `CharArray` wrapper (`use`, idempotent `wipe`, `constantTimeEquals`, masked `toString`) — decoupled from `:bridge:vault` | `P1.3` §2.2, `SecretBuffer.kt` pattern |
| 10 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialMetadataStore.kt` | Interface + `FileCredentialMetadataStore` storing **non-sensitive metadata only** (atomic JSON in `noBackupFilesDir`, zero secret fields) | `P2.1`, `P1.3` §2.1 |
| 11 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialVaultRepository.kt` | Repository interface for GitHub PATs (`save`, `list`, `replace`, `revoke`, `delete`, `withSecret`, `isTransferGateEligible`) & Cloudflare tokens (`save`, `list`, `replace`, `revokeLocal`, `withSecret`) | `P2.1`, `D-RORG-06`, `D-RORG-08`, `D-RORG-09`, `RIR-011` |
| 12 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/DefaultCredentialVaultRepository.kt` | Implementation enforcing immutable `canonicalRepoId`, rotation history (`replacedById`), local Cloudflare revoke status (`REVOKED_LOCAL`), and fail-closed `D-RORG-10` transfer eligibility check | `P2.1`, `P1.3` §2–§4, `ADD-RORG-001` |

### Group D — Android Keystore & AAD-Bound Encrypted Storage (2 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 13 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/crypto/RorgKeyProvider.kt` | `RorgKeyProvider` interface + `AndroidKeystoreRorgKeyProvider` (AES-256-GCM, non-exportable `rorg_vault_master`, randomized encryption, StrongBox preferred with TEE fallback, sanitized exceptions) | `P2.4`, `P1.3` §2.2 |
| 14 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/crypto/AadEncryptedBlobStore.kt` | AES-256-GCM encrypted blob store under `noBackupFilesDir` **calling `cipher.updateAAD(...)`** to bind `namespace\|credentialId\|canonicalRepoId`, atomic `.tmp` rename, delete-on-tamper fail closed. *(Do NOT reuse `bridge:vault`'s `CipherBlobStore` unchanged because it omits AAD.)* | `P2.4`, `P1.3` §2.2, `T-09` |

### Group E — Validation & Fail-Closed Transfer Gate (3 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 15 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/GitHubPatFormatValidator.kt` | Pure format check rejecting `ghp_`, `gho_`, `ghu_`, `ghs_`, `ghr_` (`CLASSIC_PAT_REJECTED`) and requiring `github_pat_` prefix | `D-RORG-02`, `P1.3` §4.1 Stage 1 |
| 16 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/PatValidationService.kt` | Interface + `OkHttpPatValidationService`: Stage 1 format, Stage 2 `GET /repos/{owner}/{repo}` match, Stage 3 `GET .../branches?per_page=1`, Stage 4 isolated candidate write probes (`P1.3` §4.2, pass **only** on explicit `403` `"Resource not accessible by personal access token"`). **Fail-closed:** `transferGateApproved = false` by default until `RIR-006` real-token & repo-scope tests (`P1.3` §4.3) are accepted by owner | `P2.3`, `D-RORG-10`, `RIR-006`, `ADD-RORG-001` §4 |
| 17 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/CloudflareTokenValidator.kt` | Interface + `OkHttpCloudflareTokenValidator` verifying user-supplied scoped Cloudflare token via read-only account verification endpoints (never logs token; never requests Billing/DNS/API-Token-Edit) | `D-RORG-06`, `P1.4` §2.1, `RIR-011` |

### Group F — Credential Vault UI & Manual DI (4 files)

| # | Level | Path | Purpose | Spec / Req |
|---|---|---|---|---|
| 18 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultUiState.kt` | Sealed `RorgVaultUiState` (`Loading \| Empty \| Success \| Error`), UI-safe metadata models, feedback/banner state — **zero plaintext secrets in state** | `Coding Standards.md` Stg 2–3, `P1.3` §2.2 |
| 19 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultViewModel.kt` | Constructor-injected (`CredentialVaultRepository`, `PatValidationService`, `CloudflareTokenValidator`, `CoroutineDispatcher`, `SavedStateHandle`); exposes `StateFlow<RorgVaultUiState>`; `try/catch` around suspend calls; clears secret `CharArray` immediately; surfaces `RIR-006` transfer-blocked and `RIR-011` dashboard-revoke notices | `Coding Standards.md` Stg 2–3, `D-RORG-06`, `D-RORG-09` |
| 20 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultScreen.kt` | Material 3 Compose screen (`collectAsStateWithLifecycle`, ≥ 48 dp touch targets, `contentDescription`, `snake_case` `testTag`, externalized strings, masked PAT input, explicit `P1.3` §4.1 Stage 5 attestation checkbox, retry affordances, Cloudflare local-revoke dialog) | `Coding Standards.md` Stg 2–3, `P1.3` §4.1 |
| 21 | `required` | `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/di/RorgVaultGraph.kt` | Manual constructor-injection composition root (mirroring `BridgeGraph`/`BuildBranchGraph` — **NO Hilt/Koin, NO static singletons**) taking `noBackupFilesDir`, `OkHttpClient`, and dispatchers | Repo DI convention |

---

## 4. Copy-Paste Class C Agent Instruction Prompt

```text
You are a Class C (text-only) Android Kotlin agent scaffolding Milestone 1 (Phase 2 — GitHub Credential Vault) for Gitana's RORG module (`:rorg`, package `com.inscopexlabs.gitana.rorg`).

### Environment & Hard Constraints
- You have NO network access, NO shell/Gradle runner, and NO direct repository write access.
- Work ONLY from the documents and code excerpts pasted/attached in this session. Do NOT invent repository facts, URLs, API responses, test results, or library versions.
- If a required reference file listed below was NOT pasted/attached and you need an exact detail from it, STOP and ask the operator for that excerpt instead of guessing.
- Follow `docs/Coding Standards.md` strictly:
  - Target: **Standard 1 — Functional Correctness** (Stages 1, 2, 3).
  - Work in **Author** mode. **Complete Stages 1, 2 and 3 in order in this pass.** Do not stop between stages unless a required stop applies.
  - First output your **Classification Table** (listing all 21 files, current status = `Not created`, target = `Standard 1, Stages 1–3`), then continue without waiting.
  - Re-classify every file after each stage and carry on.
  - You cannot execute: report each stage as **authored, unverified**. Never claim compilation, passing tests, a met stage, Standard 2 or Standard 3.
  - `TODO()` is allowed only for subtasks outside Standard 1 or blocked by a required stop. Never invent fake security passes.

### Architecture & Tech Stack (Must Match Repo Exactly)
- Module path: `rorg/` (Gradle `:rorg`, Android library — NO `Application`, NO `Activity`, NO launcher entry).
- `namespace = "com.inscopexlabs.gitana.rorg"`, `compileSdk 36.1`, `minSdk 26`, `JavaVersion.VERSION_11`, `compose = true`.
- Versions from `gradle/libs.versions.toml` ONLY: `agp = "9.1.1"`, `kotlin = "2.4.21"`, `composeBom = "2024.09.00"`, `kotlinxCoroutinesAndroid = "1.10.2"`, `kotlinxSerialization = "1.13.0"`, `okhttp = "5.4.0"`, `coreKtx = "1.18.0"`, `lifecycleViewmodelCompose = "2.8.7"`, `activityCompose = "1.10.1"`.
- **Manual Dependency Injection ONLY** (constructor injection via `RorgVaultGraph`, mirroring `BridgeGraph` / `BuildBranchGraph`). **Do NOT use Hilt or Koin**, even though `Coding Standards.md` mentions them generically.
- Do NOT depend on `:bridge:vault`, `:bbranch`, or Trusted Relay modules. Mirror `SecretBuffer`/`CipherBlobStore`/`KeystoreKeyProvider` patterns independently inside `:rorg`.
- Use `RorgKeyProvider` + `AadEncryptedBlobStore` under `noBackupFilesDir` **with `cipher.updateAAD(...)`** binding `namespace|credentialId|canonicalRepoId` (`P1.3` §2.2).

### Non-Negotiable RORG Security Rules (Never Violate at Any Stage)
1. **Fine-grained PATs only (`D-RORG-02`):** Reject `ghp_`, `gho_`, `ghu_`, `ghs_`, `ghr_`; require `github_pat_`.
2. **Fail-closed transfer gate (`D-RORG-10`, `ADD-RORG-001` §4, `RIR-006`):** Keep `transferGateApproved = false` by default. Never fake a passing read-only/scope probe or mark `probeStatus = PASSED_PROBES` from dummy data.
3. **No snapshots (`D-RORG-03` B, `ADD-RORG-002`):** Do not add snapshot models or builders.
4. **No agent identity (`D-RORG-07`):** Do not add `agentIdentity` fields.
5. **Cloudflare token rules (`D-RORG-06`, `RIR-011`):** Separate `CLOUDFLARE_API_TOKEN` namespace; local revoke deletes local ciphertext and sets `REVOKED_LOCAL` with instructions to revoke in the Cloudflare Dashboard; never request Billing/DNS/API-Token-Edit.
6. **Zero secret exposure (`P1.3` §2.2):** Never log PATs/tokens; never display complete PAT values after initial entry; never put secrets in `toString()`, `SharedPreferences`, backups, error messages, or UI state after submission.
7. **Immutable repository binding:** A credential's `canonicalRepoId` (`github:<owner>/<repo>`) cannot be mutated after creation.

### Exact Files to Scaffold (21 Files — One Fenced Block Each)
Output every file in exact manifest order with a heading showing its repo-relative path:
1. `rorg/build.gradle.kts`
2. `rorg/src/main/AndroidManifest.xml`
3. `rorg/src/main/res/values/strings.xml`
4. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CanonicalRepoId.kt`
5. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CommitSha.kt`
6. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/CanonicalPath.kt`
7. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/contract/RorgError.kt`
8. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialModels.kt`
9. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/RorgSecretBuffer.kt`
10. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialMetadataStore.kt`
11. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/CredentialVaultRepository.kt`
12. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/DefaultCredentialVaultRepository.kt`
13. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/crypto/RorgKeyProvider.kt`
14. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/vault/crypto/AadEncryptedBlobStore.kt`
15. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/GitHubPatFormatValidator.kt`
16. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/PatValidationService.kt`
17. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/validation/CloudflareTokenValidator.kt`
18. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultUiState.kt`
19. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultViewModel.kt`
20. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/ui/RorgVaultScreen.kt`
21. `rorg/src/main/kotlin/com/inscopexlabs/gitana/rorg/di/RorgVaultGraph.kt`

### Required Output Structure
1. **Stage Classification (Before Code):** Table listing each file's current standard/stage (`New` / `Standard 1, Stages 1–3 target`).
2. **File Blocks:** Complete file contents in fenced code blocks (`kotlin`, `xml`, or `kotlin` for `.gradle.kts`) preceded by `### FILE: <exact/relative/path>`. Do not emit ellipses (`...`) or skip imports.
3. **Post-Pass Re-Classification:** Table confirming each file's resulting stage (authored, unverified, or blocked), explicit list of remaining `TODO()` items with reasons, and confirmation that no secrets, snapshots, classic PAT bypasses, or Hilt/Koin imports were introduced.
4. **Handoff Notes:** List exact unresolved prerequisites (`RIR-006` real-token probe & repo-scope tests, `settings.gradle.kts` / `app/build.gradle.kts` integration held for the integrating agent).

Do NOT edit or emit diffs for `settings.gradle.kts`, `app/build.gradle.kts`, `BridgeGraph.kt`, or `BridgeNavHost.kt`.
```

---

## 5. Subsequent Integrating-Agent Edits (Not Part of Class C Pass)

Once the `:rorg` files are applied and reach Standard 1 Stage 3 (and compile cleanly via Gradle/CI):
- `settings.gradle.kts`: add `include(":rorg")`
- `app/build.gradle.kts`: add `implementation(project(":rorg"))`
- Wire `RorgVaultGraph` into `BridgeGraph.kt` and add a navigation entry in `BridgeNavHost.kt` (scheduled cleanly with Phase 4 installation entry point)

---

## 6. Deferred Follow-Up (Outside Standard 1)

- **Phase 2 Tests (`P2.5`, Standard 2 — Stage 5):** Separate test manifest for `CanonicalRepoIdTest`, `CommitShaTest`, `CanonicalPathTest`, `GitHubPatFormatValidatorTest`, `AadEncryptedBlobStoreTest` (including AAD swap/tamper rejection), `DefaultCredentialVaultRepositoryTest`, `OkHttpPatValidationServiceTest` (fail-closed matrix for `2xx`/`403`/`404`/`422`/`5xx`), `RorgVaultViewModelTest`, and `RorgVaultScreenTest`.
- **Real-Token Gate Verification (`RIR-006`):** Disposable-repo test run required before `transferGateApproved` may ever be enabled.
- **Phase 3 Worker Core (`P3.1`–`P3.5`):** Separate Cloudflare Workers (TS/JS) manifest under `rorg/worker/`, mirroring `relay/worker/`.
