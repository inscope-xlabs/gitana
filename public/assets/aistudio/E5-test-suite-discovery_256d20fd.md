# E5 Discovery — Principal Mapping Test Suite Inventory and Plan

**Plan reference:** §10 "Deficiencies" bullet 1: *"Focused E5 tests are not
visible in the inspected test tree."*
**Purpose:** Establish what exists, what does not, and what must be created
before any E5 test body is written. E5 is the most schema-dependent E-package
so far — most discovery here is about locating the exact schema and contracts.

## What the plan says

Plan §3 lists no E5 test file. Plan §10 says `RelayPrincipalMapper` maps
request-frame assertions to `relay-agent:<agent_id>` with `RELAY` transport,
treats scopes as advisory only, and rejects navigation frames carrying an
assertion. But none of those claims is backed by a visible test. E5 is
greenfield test work.

## Confirmatory discovery tasks

Do these before opening any E5 test PR. Record each answer in the E5 evidence
bundle under a "Discovery closed" heading.

### D-E5-1. Locate any partial coverage

Search `bridge/relay/src/test/`, `bridge/core/src/test/`, and adjacent test
trees for:

- `RelayPrincipalMapper` usages in test code
- `relay-agent:` string literals (may appear in existing assertions)
- `Principal` / `RELAY` transport references in tests
- `asserted_by` / `scopes` / `agent_id` in test payload fixtures
- BridgeService policy tests that exercise a `Principal` from any source

If partial coverage exists, **convert the relevant item from CREATE to
ENHANCE** in that file. Record path in E5 evidence bundle.

### D-E5-2. Confirm the framework

Open `RelayFrameLimitsB10Test` (or whatever the relay module's only visible
test is after E3 discovery) and record:

- JUnit 4 or JUnit 5?
- `kotlin.test` assertions or AssertJ or JUnit assertions?
- Any coroutine-test usage?
- MockK / Mockito-Kotlin / hand-rolled fakes?

Adjust E5 scaffold imports to match. Do not mix conventions.

### D-E5-3. Confirm `RelayPrincipalMapper` surface

Read `RelayPrincipalMapper.kt` and record:

- What **input type** does it accept? (`RelayAssertion`? `NavFrame`? raw map?)
- What **return type** does it produce? (`Principal`? sealed `MappedPrincipal`?)
- Does it throw, or return a sealed `Rejected` variant, on invalid input?
- Is it `object`, `class`, `interface`? Injectable or singleton?
- Does it have a timestamp freshness check at all?

Items 2, 3, 4, 6, 8 all depend on this surface. Do not guess.

### D-E5-4. Locate the exact schema for the assertion

This is the critical discovery. Find the schema that defines:

- **Agent ID** — syntax (regex? UUID? provider-scoped?) and length limit
- **`asserted_by`** — allowed values, expected type (string? enum?)
- **Timestamp** — format (epoch millis? RFC 3339? ISO 8601?), precision,
  required freshness window (seconds? minutes?), allowed future skew
- **Scopes** — shape (array of strings? array of structured objects? map?),
  allowed values, whether empty is legal, whether unknown scopes are refused
  or ignored

Sources to check, in order:
1. `bridge/contracts/` — especially any principal / assertion schema
2. `docs/x31/merged-plan.md` — O5/O6 decision record (per E4 item 8)
3. `relay/worker/src/types.ts` — any shared types
4. XGN reference documents cited by the plan
5. `RelayPrincipalMapper.kt` KDoc — as a last resort, noting that KDoc is
   not authoritative if it conflicts with schema

**Do not infer the schema from the current implementation** — the plan
explicitly says a non-blank timestamp check may be insufficient. The schema
is authoritative, not the code.

Record the exact schema path and a snapshot of the relevant section in the
E5 evidence bundle. Item 2–4 assertions depend on this snapshot, not on any
prior conversation.

### D-E5-5. Locate the BridgeService policy gate entry point

Item 5 requires proving that a relay-mapped principal passes through the
**same** policy gate as a local-transport request. Find:

- The class/method that checks a `Principal` against repository / operation /
  path authorization
- Whether the gate is a single entry point or scattered across multiple
  check sites
- Whether existing tests exercise it (helps D-E5-8)

If the gate is not a single entry point, item 5 becomes "prove every
authorization site is reached equally" — a harder test. Record.

### D-E5-6. Confirm phone session state shape

Item 6 requires proving principal/session/request ID and timestamps are
phone-owned. Find:

- Where the phone's session record lives (which class, which fields)
- The exact field names for session ID, request ID, timestamps
- How a nav frame is associated with its session at map time

Without this, item 6 cannot assert "the mapper used the phone's values, not
the frame's."

### D-E5-7. Confirm `Principal` type shape

Read the `Principal` class/interface:

- Fields (id, transport, session, scopes, timestamps?)
- Constructor / factory methods
- Whether transport is an enum (`RELAY`, `LOCAL`) or a string
- Whether `relay-agent:<agent_id>` is the canonical ID format or one of several

Items 2 and 6 depend on this shape for assertions.

### D-E5-8. Locate existing BridgeService policy tests

Item 5 is often better as an **ENHANCE** than a CREATE: if BridgeService
policy gate already has tests covering local-origin principals, adding a
relay-origin case to that suite is cleaner than a new file. Search for:

- `BridgeServiceTest`, `PolicyGateTest`, `AccessGateTest`, or similar
- Any test asserting `Principal.transport == LOCAL` flows through authorization
- Any test parameterized over principal origin

If found, convert item 5 to ENHANCE in that file. Record path.

## Files to be created (subject to D-E5-1 / D-E5-8 adjustment)

| Plan item | Proposed test file | Approx test count |
|---|---|---|
| 2 | `RelayPrincipalSchemaValidationTest.kt` | 8 |
| 3 | `RelayPrincipalTimestampFreshnessTest.kt` | 7 |
| 4 | `RelayPrincipalScopesShapeTest.kt` | 7 |
| 5 | `RelayPrincipalPolicyGateTest.kt` (or ENHANCE existing) | 5 |
| 6 | `RelayPrincipalIdentityOwnershipTest.kt` | 7 |
| 7 | `RelayPrincipalScopeBypassTest.kt` | 6 |
| 8 | `RelayPrincipalRejectionTest.kt` | 8 |

Total: 7 new files, ~48 new tests (subject to D-E5-8 conversion).

## Shared helpers required

- `fakeAssertion(...)` — builds a minimal valid assertion for use across
  items 2, 3, 4, 6, 7, 8. Create once in
  `principalTestFixtures.kt`.
- `fakePhoneSession(...)` — builds a session record with known IDs. Item 6
  only, but may be useful for item 5.
- `capturingLogger()` — reused from E3 if present.
- `withPolicySpy()` — instruments BridgeService policy gate entry. Items 5,
  7. Build once.

Do not duplicate E3/E4 helpers (`withMockRelay`, `withSpyMapper`,
`capturingLogger`). Cross-reference their indexes.

## Exit criteria for this discovery doc

- [ ] D-E5-1 closed: no hidden E5 coverage, or targeted file identified
- [ ] D-E5-2 closed: framework confirmed
- [ ] D-E5-3 closed: mapper surface confirmed, recorded
- [ ] D-E5-4 closed: exact schema snapshot captured and cited
- [ ] D-E5-5 closed: policy gate entry point located
- [ ] D-E5-6 closed: phone session state shape confirmed
- [ ] D-E5-7 closed: `Principal` shape confirmed
- [ ] D-E5-8 closed: item 5 CREATE vs ENHANCE decided
- [ ] All closures recorded in the E5 evidence bundle against the baseline
      commit SHA