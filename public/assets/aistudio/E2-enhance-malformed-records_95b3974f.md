# E2 Enhancement — Malformed Registry Records Fail Closed

**Target file:** `relay/worker/test/navigation.test.ts`
**Plan reference:** §7 "Deficiencies and required tests" item 3.

## Discovery note

Same discovery caveat as Output 2. Move to whatever file currently owns
registry-parse tests.

## Current coverage

Plan §7 states "Registry reads parse and validate records." The exact
malformed-record matrix is not evidenced.

## What is missing

The full fail-closed matrix for registry record parsing:

1. **Malformed JSON** — invalid syntax, truncated, empty string
2. **Missing required fields** — no `deviceId`, no `expiry`, no `hash`
3. **Wrong field types** — `deviceId` as number, `expiry` as string,
   `hash` as array, `expiry` as boolean
4. **Blank device IDs** — `""`, whitespace-only, `"\0"`
5. **Oversized records** — record blob exceeding allowed size
6. **Null values** — explicitly `null` on required fields
7. **Unicode / encoding** — device ID containing non-ASCII, control
   characters, or BOM
8. **Extra unexpected fields** — should be tolerated or refused per contract
   (confirm from `registry.ts`; do not assume)

## Required enhancements (proposed test names)

| Test name | Class |
|---|---|
| `registry: malformed JSON refused with safe error` | malformed JSON |
| `registry: truncated JSON refused` | malformed JSON |
| `registry: empty string value refused` | malformed JSON |
| `registry: missing deviceId refused` | missing field |
| `registry: missing expiry refused` | missing field |
| `registry: missing hash refused` | missing field |
| `registry: deviceId as number refused` | wrong type |
| `registry: expiry as string refused` | wrong type |
| `registry: hash as array refused` | wrong type |
| `registry: expiry as boolean refused` | wrong type |
| `registry: blank deviceId (empty string) refused` | blank |
| `registry: whitespace-only deviceId refused` | blank |
| `registry: null on required field refused` | null |
| `registry: oversized record refused` | size |
| `registry: non-ASCII deviceId refused or normalised per contract` | encoding |
| `registry: extra unexpected field tolerated or refused per contract` | contract |
| `registry: malformed record does not leak field values in error body` | leak prevention |

## Safe-error requirement

Malformed-record refusals must not echo the malformed input back. Assert the
response body does not contain the malformed value (regex over body text).
This overlaps with E1's `privacy.test.ts`, but E1 covers logging/persistence;
this covers **response echo**.

## Non-goals

- Expiry boundary is item 2.
- No-device-contact on malformed is item 6.

## Acceptance

- All rows above pass.
- Each refusal is proven to reach no DO (cross-check with item 6 once that
  test exists; a light assertion here is fine).
- Contract ambiguity (extra fields tolerated vs refused) documented in a
  comment; do not silently pick one.