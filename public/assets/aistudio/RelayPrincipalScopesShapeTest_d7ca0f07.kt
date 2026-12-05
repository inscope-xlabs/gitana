/**
 * E5 — Scopes shape validation against exact schema.
 *
 * Plan reference: §10 "Deficiencies" bullet 2 (part 3 of 3).
 * Primary source: bridge/relay/.../RelayPrincipalMapper.kt
 *
 * Proves the mapper enforces the schema for scopes SHAPE (not whether scopes
 * are effective — that is item 7). Two assertions coexist:
 *   - shape: scopes must be an array/map/enum-of-strings per schema
 *   - content: unknown scopes are refused or ignored per schema
 *
 * The plan's current-evidence statement says scopes are "advisory only" —
 * meaning they don't drive authorization. That does NOT mean shape is
 * ignored. A malformed scopes field should still fail closed.
 *
 * Depends on D-E5-4 (scopes schema) being closed.
 */
package com.inscope.gitana.bridge.relay

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class RelayPrincipalScopesShapeTest {

    private fun mapWithScopes(_scopes: Any?): Unit =
        fail("TODO: mapWithScopes helper not implemented")

    // ---------------------------------------------------------------
    // Shape — structural conformance
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `scopes as an array of strings is accepted per schema`() {
        TODO("confirm array-of-strings vs map vs object from D-E5-4")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `empty scopes array is accepted or refused per contract`() {
        TODO("record which; do not assume")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `missing scopes field is accepted or refused per contract`() {
        TODO("record which")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `scopes as a bare string is refused`() {
        TODO("type mismatch — string where array expected")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `scopes as an object (not array) is refused`() {
        TODO("type mismatch")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `scopes containing a null element is refused`() {
        TODO("null element in array")
    }

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `scopes containing a non-string element is refused`() {
        TODO("numeric or nested object element")
    }

    // ---------------------------------------------------------------
    // Content — unknown scope names
    // ---------------------------------------------------------------

    @Test @Ignore("E5: scaffold — depends on D-E5-4")
    fun `unknown scope name is refused or ignored per schema`() {
        TODO("per D-E5-4 — do not assume; the schema may be open or closed")
    }

    @Test @Ignore("E5: scaffold")
    fun `scopes shape rejection does not leak scope content into exception`() {
        TODO("assert error text does not echo the supplied scope names")
    }
}