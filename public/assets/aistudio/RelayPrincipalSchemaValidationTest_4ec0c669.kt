/**
 * E5 — Agent ID syntax/length and asserted_by schema conformance.
 *
 * Plan reference: §10 "Deficiencies" bullet 2 (part 1 of 3).
 * Primary source: bridge/relay/.../RelayPrincipalMapper.kt
 *
 * Proves the mapper enforces the exact schema for:
 *   - agent_id syntax and length (per D-E5-4 snapshot)
 *   - asserted_by value and type (per D-E5-4 snapshot)
 *
 * Scope-shape validation is in RelayPrincipalScopesShapeTest.kt.
 * Timestamp freshness is in RelayPrincipalTimestampFreshnessTest.kt.
 *
 * Depends on D-E5-3 (mapper surface) and D-E5-4 (exact schema) being closed.
 * Do NOT populate test cases with invented schema rules — every assertion
 * below must cite a line from the D-E5-4 snapshot.
 */
package com.inscope.gitana.bridge.relay // match RelayPrincipalMapper.kt package

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalSchemaValidationTest {

    // TODO: adjust to real mapper surface after D-E5-3.
    private fun map(_assertion: FakeAssertion): Unit =
        fail("TODO: map helper not implemented — see D-E5-3")

    private fun assertRejected(_result: Any) {
        // TODO: adapt to real Rejected variant type
        fail("TODO: assertRejected helper")
    }

    private fun assertAccepted(_result: Any) {
        fail("TODO: assertAccepted helper")
    }

    // ---------------------------------------------------------------
    // agent_id — schema conformance
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `agent_id with valid syntax is accepted`() {
        TODO("populate from D-E5-4 snapshot — cite the schema line in a comment")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `agent_id at exact max length is accepted`() {
        TODO("boundary: length == schema max")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `agent_id one character over max length is refused`() {
        TODO("boundary: length == max + 1")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `agent_id with disallowed characters is refused`() {
        TODO("non-alphanumeric, whitespace, control chars, non-ASCII per schema")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `blank agent_id is refused`() {
        TODO("empty string, whitespace-only")
    }

    // ---------------------------------------------------------------
    // asserted_by — schema conformance
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `asserted_by with allowed value is accepted`() {
        TODO("per schema enum/format")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `asserted_by with unknown value is refused`() {
        TODO("value outside the allowed set")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `missing asserted_by is refused`() {
        TODO("field absent entirely")
    }

    @Test @Ignore("E5: scaffold")
    fun `privacy: schema rejection exception contains no assertion payload`() {
        TODO("assert rejected error does not echo agent_id, asserted_by, or any token")
    }
}