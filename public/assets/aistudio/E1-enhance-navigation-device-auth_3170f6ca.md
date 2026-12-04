# E1 Enhancement — Device Authentication Failure Matrix

**Target file:** `relay/worker/test/navigation.test.ts`
**Plan reference:** §6 "Deficiencies" item 4; §6 "Required tests" bullet 3.

## Current coverage

Per plan §3/§6: `navigation.test.ts` covers **missing** and **unknown** device
credential. That is the happy-refusal slice.

## What is missing

The full malformed / mismatch / lifecycle matrix required for a fail-closed
device-auth boundary:

1. **Malformed bearer**
   - `Authorization` header missing entirely
   - `Authorization` header not of the form `Bearer <token>`
   - `Bearer` with extra whitespace / case variants that the contract does not permit
   - `Bearer` with trailing garbage
2. **Non-32-byte credential**
   - shorter than 32 bytes
   - longer than 32 bytes
   - correct length, non-base64url characters
3. **Non-32-byte nonce**
   - same triple as credential, applied to the nonce field
4. **Wrong credential**
   - well-formed 32-byte credential that does not match the registered verifier
5. **Stale registration**
   - credential was valid but registration TTL elapsed (advance fake clock)
6. **Rotation / revocation**
   - old credential after rotation rejected
   - revoked credential rejected before any DO contact
7. **Credential never accepted from query parameters**
   - `?credential=…` / `?nonce=…` must NOT authenticate
8. **Credential never returned in responses**
   - assert response bodies (success and every failure) do not contain the credential value
9. **Health endpoint reveals no device/account info**
   - body of `GET /health` must not include device IDs, credential prefixes, counts, or account identifiers

## Required enhancements (proposed test names)

| Test name | Assertion |
|---|---|
| `device-auth: missing Authorization → 401` | status + error schema |
| `device-auth: malformed Authorization scheme → 401` | status + error schema |
| `device-auth: Bearer with trailing garbage → 401` | status |
| `device-auth: credential != 32 bytes (short/long) → 401` | status |
| `device-auth: credential non-base64url chars → 401` | status |
| `device-auth: nonce != 32 bytes → 401` | status |
| `device-auth: wrong but well-formed credential → 401` | status |
| `device-auth: stale registration (fake clock) → 401` | status |
| `device-auth: rotated credential — old rejected` | status |
| `device-auth: revoked credential — rejected pre-DO` | spy on DO binding, assert not called |
| `device-auth: query-parameter credential is ignored` | `?credential=…` + no header → 401 |
| `device-auth: response body never echoes credential` | regex/snapshot over all failure bodies |
| `health: response reveals no device/account info` | snapshot of allowed body fields only |

## Non-goals

- This doc does **not** cover route/method matrix (item 1) or response headers
  broadly (item 7). Keep those out to avoid duplication.
- Revocation storage mechanism is out of scope for E1; only the *observable
  behaviour* (revoked credential rejected without DO contact) is tested here.

## Acceptance

- All rows above pass.
- `DO` binding is instrumented once (spy/wrapper) and reused by the "revoked /
  stale / query-param" cases to prove **no device contact**.
- Health-endpoint snapshot is added to the CI report.
- No credential value appears in any asserted body (regex over the whole
  response text, not just known fields).