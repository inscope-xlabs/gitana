# E1 Enhancement — Form Validation Edge-Case Matrix

**Target file:** `relay/worker/test/form.test.ts`
**Plan reference:** §6 "Deficiencies" item 5; §6 "Required tests" bullet 1 (form portion).

## Current coverage

`form.test.ts` exists and validates the base form. Its current cases are not
enumerated in the plan, but §6 explicitly says the form matrix is incomplete.

## What is missing

The negative/edge matrix required for a Standard 1 form validator:

1. **Duplicate parameters**
   - duplicate key with same value
   - duplicate key with different value
   - duplicate key appearing in different parameter order
2. **Unknown parameters**
   - single unknown key
   - multiple unknown keys
   - unknown key with empty value
3. **Parameter order**
   - required params in reverse order still accepted (per contract)
   - duplicate ordering where order matters (e.g. first vs last wins — assert
     the contract-specified behaviour, not an assumption)
4. **Length limits**
   - URL length at limit / one over
   - command value length at limit / one over
   - total body size at limit / one over
   - lengths measured in **UTF-8 bytes**, not JS `string.length`
5. **Encoding**
   - valid percent-encoding round-trips
   - malformed percent-encoding (`%`, `%Z`, `%1`) refused
   - `+` vs `%20` handling matches contract
   - non-ASCII UTF-8 correctly decoded
6. **Invalid sequence**
   - non-integer
   - negative
   - zero (if contract requires positive)
   - integer overflow (2^31, 2^53, bigint boundary)
   - leading `+` / leading zeros
7. **Rate limits**
   - N requests under threshold pass
   - N+1 refused with 429
   - burst pattern hits 429
   - cooldown allows recovery (fake clock)
8. **Forbidden methods**
   - methods outside the allowed set refused at form layer (if applicable)
   - body on GET refused if contract disallows
9. **Malformed percent-encoding / malformed body**
   - non-form content-type
   - empty body
   - truncated body

## Required enhancements (proposed test names)

| Test name | Class |
|---|---|
| `form: duplicate key with same value refused` | duplicate |
| `form: duplicate key with different value refused` | duplicate |
| `form: unknown parameter refused` | unknown |
| `form: multiple unknown parameters refused` | unknown |
| `form: required params in any order accepted` | order |
| `form: URL length == limit accepted` | length |
| `form: URL length == limit+1 refused` | length |
| `form: command bytes == limit accepted` | length (UTF-8) |
| `form: command bytes == limit+1 refused` | length (UTF-8) |
| `form: multi-byte UTF-8 command respects byte limit` | length (UTF-8) |
| `form: valid percent-encoding round-trip` | encoding |
| `form: malformed percent-encoding refused (%, %Z, %1)` | encoding |
| `form: sequence non-integer refused` | sequence |
| `form: sequence negative refused` | sequence |
| `form: sequence overflow refused` | sequence |
| `form: rate-limit N under threshold pass` | rate |
| `form: rate-limit N+1 → 429` | rate |
| `form: rate-limit recovers after cooldown (fake clock)` | rate |
| `form: forbidden method refused at form layer` | method |
| `form: missing required field refused` | required |

## Measurement caution

Length assertions MUST use `new TextEncoder().encode(value).length`, not
`value.length`. A passing test that uses `.length` would give false confidence
and is itself a Standard 1 defect in the test.

## Non-goals

- Rate-limit *storage* mechanism is out of scope; only observable 429 behaviour
  and recovery are asserted.
- Route × method matrix belongs to item 1 (`navigation.test.ts`). Do not
  duplicate.