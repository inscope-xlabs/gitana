package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Validator
import com.inscopexlabs.gitana.bbranch.v31.dossier.ContextManifest
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeInput
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the freeze gate of the dossier.
 */
class FreezeGateTest {

    private fun gatesOf(outcome: FreezeOutcome): List<String> = outcome.failedGates

    private fun inputOf(
        contract: Btc12Contract = V31Fixture.contract(),
        dossier: DossierTree = V31Fixture.dossier(),
        manifest: ContextManifest? = V31Fixture.manifest(),
        treeSha: String? = V31Fixture.TREE_SHA,
    ): FreezeInput = FreezeInput(
        contract = contract,
        dossier = dossier,
        manifest = manifest,
        dossierTreeSha = treeSha,
        frozenAt = V31Fixture.FROZEN_AT,
    )

    private fun dossierWith(extra: Map<String, String>, without: Set<String> = emptySet()): DossierTree {
        val content = V31Fixture.dossierContent()
            .filterKeys { path -> !without.contains(path) }
            .toMutableMap()
        content[V31.CONTRACT_PATH] = V31Fixture.contractText().toByteArray(Charsets.UTF_8)
        for ((path, text) in extra) {
            content[path] = text.toByteArray(Charsets.UTF_8)
        }
        return DossierTree.of(content)
    }

    @Test
    fun `a valid dossier passes every gate and yields a baseline record`() {
        val outcome = FreezeGate.evaluate(inputOf())
        assertEquals(emptyList<String>(), outcome.failures.map { it.gate + " " + it.message })
        assertTrue(outcome.passed)
        val baseline = outcome.baseline
        assertNotNull(baseline)
        assertEquals(V31Fixture.TASK_ID, baseline!!.taskId)
        assertEquals(V31Fixture.BRANCH, baseline.taskBranch)
        assertEquals(V31Fixture.BASE_SHA, baseline.baseSha)
        assertEquals("1.3", baseline.contractSchemaVersion)
        assertEquals("frozen", baseline.state)
        assertEquals(V31Fixture.FROZEN_AT, baseline.frozenAt)
        assertEquals(64, baseline.contractSha.length)
        assertEquals(64, baseline.dossierManifestSha.length)
        assertEquals(64, baseline.dossierDigestSha.length)
        assertEquals(V31Fixture.TREE_SHA, baseline.dossierTreeSha)
        assertTrue(baseline.dossierFiles.isNotEmpty())
    }

    @Test
    fun `the contract of the fixture carries a digest`() {
        val contract = V31Fixture.contract()
        assertEquals(64, contract.contractSha.length)
        assertEquals(V31Fixture.TASK_ID, contract.taskId)
    }

    @Test
    fun `a budget that is too small refuses the freeze`() {
        val text = V31Fixture.contractText().replace("spec_bytes: 262144", "spec_bytes: 10")
        val outcome = FreezeGate.evaluate(inputOf(contract = Btc12Contract.parse(text)))
        assertTrue(gatesOf(outcome).contains("F4"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a context file that is missing refuses the freeze`() {
        val outcome = FreezeGate.evaluate(
            inputOf(dossier = dossierWith(emptyMap(), setOf(".build-branch/dossier/context/files/api.yaml"))),
        )
        assertTrue(gatesOf(outcome).contains("F5"))
        assertTrue(gatesOf(outcome).contains("F6"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a required reference that is not captured refuses a self contained task`() {
        val manifest = V31Fixture.manifestText()
            .replace("resolution: " + V31Fixture.QUOTE + "captured" + V31Fixture.QUOTE, "resolution: " + V31Fixture.QUOTE + "unstable" + V31Fixture.QUOTE)
        val outcome = FreezeGate.evaluate(inputOf(manifest = ContextManifest.parse(manifest)))
        assertTrue(gatesOf(outcome).contains("F6"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a file that belongs to no category refuses the freeze`() {
        val outcome = FreezeGate.evaluate(inputOf(dossier = dossierWith(mapOf("bbranch/other.md" to "stray\n"))))
        assertTrue(gatesOf(outcome).contains("F3"))
        assertTrue(gatesOf(outcome).contains("F8"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a handoff without a digest file refuses the freeze`() {
        val outcome = FreezeGate.evaluate(
            inputOf(
                dossier = dossierWith(
                    emptyMap(),
                    setOf(".build-branch/dossier/handoff/" + V31Fixture.ASSIGNMENT_ID + ".sha256"),
                ),
            ),
        )
        assertTrue(gatesOf(outcome).contains("F9"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a credential in the dossier refuses the freeze`() {
        val outcome = FreezeGate.evaluate(
            inputOf(dossier = dossierWith(mapOf(".build-branch/dossier/context/files/key.txt" to "ghp_012345678901234567890123456789012345\n"))),
        )
        assertTrue(gatesOf(outcome).contains("F10"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `an unknown identity of the tree refuses the freeze`() {
        val outcome = FreezeGate.evaluate(inputOf(treeSha = null))
        assertTrue(gatesOf(outcome).contains("F2"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a contract that breaks the schema refuses the freeze`() {
        val text = V31Fixture.contractText().replace("version: " + V31Fixture.QUOTE + "1.3" + V31Fixture.QUOTE, "version: " + V31Fixture.QUOTE + "1.4" + V31Fixture.QUOTE)
        val outcome = FreezeGate.evaluate(inputOf(contract = Btc12Contract.parse(text)))
        assertTrue(gatesOf(outcome).contains("F1"))
        assertNull(outcome.baseline)
    }

    @Test
    fun `a contract on the legacy version 1_2 still validates but cannot be frozen`() {
        val legacy = V31Fixture.contractText()
            .replace("version: " + V31Fixture.QUOTE + "1.3" + V31Fixture.QUOTE, "version: " + V31Fixture.QUOTE + "1.2" + V31Fixture.QUOTE)
            .replace("  profile: " + V31Fixture.QUOTE + "dossier" + V31Fixture.QUOTE + "\n", "")
        val contract = Btc12Contract.parse(legacy)

        assertEquals(emptyList<Any>(), Btc12Validator.validate(contract))
        val outcome = FreezeGate.evaluate(inputOf(contract = contract))
        assertTrue(outcome.failures.any { it.code == "LEGACY_CONTRACT_VERSION" })
        assertNull(outcome.baseline)
    }

    @Test
    fun `a single_branch contract is refused by the dossier flow`() {
        val text = V31Fixture.contractText()
            .replace(V31Fixture.QUOTE + "dossier" + V31Fixture.QUOTE + "\ntask:", V31Fixture.QUOTE + "single_branch" + V31Fixture.QUOTE + "\ntask:")
        val issues = Btc12Validator.validate(Btc12Contract.parse(text))
        assertTrue(issues.any { it.field == "contract.profile" })
    }
}
