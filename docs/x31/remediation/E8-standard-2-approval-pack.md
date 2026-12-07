# E8 Link security: Standard 2 approval pack

**Prepared:** 7 December 2026, at the owner's direction to clear every blocking issue, using sensible defaults where a
decision was needed. **Status: `STANDARD_2_COMPLETE` (7 December 2026).** The owner approved every decision, question
and acceptance statement below on 7 December 2026 (see section 7), and CI passed. Nothing here has run on a device or a
deployed relay, and IR-008 stays open until a retry is shown through one.

## 1. What blocked E8, and what was done

| # | Blocker (from the plan and register) | Action in this pass | Left open |
|---|---|---|---|
| 1 | **IR-008.** The Worker kept one capability hash per device and removed the replaced one at once, so the relay refused the 90 second byte-identical retry before the phone saw it. | `relay/worker`: the replaced capability stays routable for `RETRY_GRACE_SECONDS` (90), capped at its own expiry. The relay forwards; the phone decides between retry and reuse. One replaced link is kept; an older one is revoked at once; session end and `capability_revoke` remove both. Tests rewritten and added in `registry-lifecycle.test.ts`. | Deployment and a retry through a deployed relay (the register's closing condition). Needs the owner's go-ahead per O7. |
| 2 | **Two places issue relay links** (`RelayClient.registerCapability` and `CapabilityRegistry`). | Reviewed. Already reconciled by the 5 December adapter: the issuer's first link is **adopted** into the registry on first delivery (`RelayNavigationAdapter.adopt`, only if it matches the session's stored credential hash); every later link is created by `CapabilityRegistry` and announced with `registerCapabilityValue`. The registry is the single authority. Recorded as decision D2 below. No code change. | Owner approval of D2. |
| 3 | **Dependency on S5 (and E6).** | Reviewed. S5 is `STANDARD_2_COMPLETE once CI is green` (4 December) for the gate and bridge service on both channels. `RelayNavigationAdapterTest` runs the **real** `SessionAccessGate` (through `S5Fixture`). The open S5 item, IR-004, concerns the local HTTP routes and is not an E8 input. Recorded as decision D3. No code change. | Owner approval of D3. CI green on S5. |
| 4 | **Stage 5 acceptance checks undelivered.** | The seven focused suites named in `E8-test-suite-discovery.md` and the composition test already exist on `main` (88 tests in `bridge/core`, 4 in `app`). Mapped to acceptance statements below. The plan text had not been updated; this pass updates it. | The suites have not been run in this pass (see section 5). |

## 2. Defaults adopted (the owner may veto any)

| # | Default | Why |
|---|---|---|
| D1 | Grace window is 90 seconds from the moment the replacement is registered, one replaced link at a time, never past the link's own 10 minute expiry. | Matches the 90 second retry window of E8 and the phone cache. Registration follows consumption by milliseconds, so the relay can forward a retry a few milliseconds after the phone's window closes; the phone then treats it as reuse (fail closed), which is the specified behaviour. |
| D2 | `CapabilityRegistry` is the single authority for links. The relay issuer's first link is a bootstrap value the registry adopts; it is not refactored away. | Smallest change that keeps one source of truth; already tested (`the first link shows the locked panel…`, `a first link that has lapsed is not taken in`). |
| D3 | E8's S5 dependency is satisfied by S5 Standard 2 on the relay channel plus the adapter tests on the real gate. E6 at Standard 1 is sufficient: the plan names only S5, E2 and E8 as Standard 2 gates before G1 or G2. | IR-004 (local HTTP) does not touch relay links. |
| D4 | E8 Standard 2 scope is link security: `CapabilityRegistry`, its wiring in `BridgeGraph`, the adapter's link handling and the Worker's routing of replaced links. Commands and drafts (E7) and channel qualification (E9) keep their own passes. | Keeps one stage per pass. |
| D5 | IR-008 stays **Open** until a retry has been shown through a deployed relay; E8 Standard 2 does not wait for that. | The register's own closing condition; deployment is a G-phase action (O7). |

## 3. Questions for approval

Each question has a proposed answer. Replying "approved" accepts every proposed answer.

| ID | Question | Proposed answer |
|---|---|---|
| Q-E8-1 | Approve the Worker change (grace window, D1)? | Yes |
| Q-E8-2 | Approve the registry as the single issuing authority with the first link adopted (D2)? | Yes |
| Q-E8-3 | Accept E6 at Standard 1 and S5's relay-channel evidence as satisfying E8's dependencies (D3)? | Yes |
| Q-E8-4 | Approve the Standard 2 scope for E8 (D4)? | Yes |
| Q-E8-5 | Keep IR-008 open until the deployed-relay check (D5)? | Yes |
| Q-E8-6 | Approve a deployment of the Worker once CI is green (O7 default: manual dispatch, protected environment, dedicated account)? | Yes, after merge; the owner supplies the account and secret |

## 4. Acceptance statements

E8 is accepted at Standard 2 when each statement holds, shown by the named evidence passing in CI.

| ID | Statement | Evidence |
|---|---|---|
| AS-E8-1 | A link is `cap_` plus 22 base64url characters from 128 bits of `SecureRandom`, lives 10 minutes, and expiry is inclusive; a backward clock jump never extends it. | `CapabilityRegistryBindingIntegrityTest`, `CapabilityRegistryExpiryBoundaryTest`, `CapabilityRegistryTest` |
| AS-E8-2 | A link is used up only by an accepted command that advances `seq`; opening the bare current link consumes nothing, and a consumed, expired or revoked link never answers a bare read. | `CapabilityRegistryBareLinkTest`, `CapabilityRegistryTest` |
| AS-E8-3 | Acceptance requires the full binding (session, grant digest, node, expected `seq`, permitted commands); a tampered entry grants nothing. | `CapabilityRegistryBindingIntegrityTest` |
| AS-E8-4 | A byte-identical retry within 90 seconds returns the reply cached on the phone and runs nothing twice, including concurrently; the fingerprint ignores parameter order and equivalent percent-encoding but not method, path or duplicate-parameter order. | `CapabilityRegistryRetryCacheTest`, `CapabilityRegistryAtomicConsumptionTest`, `RelayNavigationAdapterTest` |
| AS-E8-5 | The relay forwards a retry on a replaced link for at most 90 seconds (never past the link's own expiry), refuses it without contacting a device afterwards, keeps one replaced link, and drops both links on session end or revoke. | `relay/worker/test/registry-lifecycle.test.ts` (new and rewritten cases) |
| AS-E8-6 | Any other reuse refuses the request, suspends the session, drops drafts, cancels undispatched requests and alerts the operator, without capability values, session ids or reply bytes in logs or alerts. | `CapabilityRegistryReuseSuspensionTest`, `CapabilityRegistryCompositionS2Test` |
| AS-E8-7 | Session end, revoke, expiry and grant change invalidate links at once and clear cached replies. | `CapabilityRegistryInvalidationTest`, `CapabilityRegistryCompositionS2Test` |
| AS-E8-8 | The registry is the only authority: the first link is adopted only against the session's stored credential, the relay is told of a new link before it is returned, and a failed registration keeps the current link. | `RelayNavigationAdapterTest` |
| AS-E8-9 | The adapter's refusals come from the real access gate on the relay channel. | `RelayNavigationAdapterTest` (through `S5Fixture`), `SessionGrantRulesS5Test`, `SessionAccessLifecycleS5Test` |

## 5. What was verified, and what was not

- **Read and traced:** the Worker routing and registration path, the phone registry and adapter flow, `BridgeGraph`
  wiring, the plan and register entries, and the test names above.
- **Not run by the author:** the Worker tests (no `node_modules`; the session could not install packages) and the Gradle
  build and unit tests (no network for Gradle). The change and its tests were checked by reading only. CI on the pull
  request is the evidence, and it passed (section 7).
- **Not claimed:** nothing about a deployed relay, a device, or Cloudflare KV timing beyond what the tests fake.

Commands CI should run for this change: `cd relay/worker && npm ci && npm test`, and
`./gradlew :bridge:core:test :app:testDebugUnitTest`.

## 6. Completion note (added to the plan on 7 December 2026)

> **E8 Standard 2 (7 December 2026): Link security brought to Standard 2, Stages 4 and 5.** Worker and phone suites
> pass (CI runs below). IR-008 fixed in the Worker (replaced link routable for 90 seconds); IR-008 closes when a retry
> has been shown through a deployed relay. Decisions D1 to D5 approved on 7 December 2026.

## 7. Approval and evidence

| Item | Record |
|---|---|
| Approved by | The owner, 7 December 2026: "I agree to everything and approve all attached changes" |
| Decisions | D1 to D5 approved |
| Questions | Q-E8-1 to Q-E8-5 answered yes. Q-E8-6 answered yes: deploy after merge, once the owner supplies the account and secret (O7). |
| Acceptance statements | AS-E8-1 to AS-E8-9 accepted |
| Pull request | [#76](https://github.com/inscope-xlabs/gitana/pull/76), merged |
| CI on `b95e0fb` | `Relay Worker Tests` ([run 47899168229](https://github.com/inscope-xlabs/gitana/actions/runs/47899168229)): success. `Build Debug APK` ([run 47899168199](https://github.com/inscope-xlabs/gitana/actions/runs/47899168199)): success; it runs `testDebugUnitTest test` across every module, which covers the `bridge/core` and `app` suites named in section 4. |
| Still open | IR-008 (deployed-relay retry check), and the device checks of G5. |
