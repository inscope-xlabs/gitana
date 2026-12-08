package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierIdentity
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the identity of a frozen dossier.
 */
class DossierIdentityTest {

    @Test
    fun `an untouched dossier keeps its identity`() {
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        assertTrue(baseline != null)
        assertEquals(emptyList<String>(), DossierIdentity.verify(baseline!!, V31Fixture.dossier()))
    }

    @Test
    fun `a changed file breaks the identity of the dossier`() {
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        assertTrue(baseline != null)
        val content = V31Fixture.dossierContent().toMutableMap()
        content[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        content[".build-branch/dossier/spec/spec.md"] = "changed\n".toByteArray(Charsets.UTF_8)
        val problems = DossierIdentity.verify(baseline!!, com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree.of(content))
        assertTrue(problems.isNotEmpty())
    }

    @Test
    fun `a file that was added after the freeze breaks the identity of the dossier`() {
        val baseline = FreezeGate.evaluate(V31Fixture.freezeInput()).baseline
        assertTrue(baseline != null)
        val content = V31Fixture.dossierContent().toMutableMap()
        content[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        content[".build-branch/dossier/spec/extra.md"] = "extra\n".toByteArray(Charsets.UTF_8)
        val problems = DossierIdentity.verify(baseline!!, com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree.of(content))
        assertTrue(problems.isNotEmpty())
    }
}
