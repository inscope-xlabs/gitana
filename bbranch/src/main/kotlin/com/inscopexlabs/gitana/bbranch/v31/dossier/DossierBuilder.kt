package com.inscopexlabs.gitana.bbranch.v31.dossier

import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract

/**
 * The result of the building of a dossier.
 *
 * @property tree the tree of the dossier, when it could be built.
 * @property problems the reasons why the dossier could not be built.
 */
data class DossierBuild(val tree: DossierTree?, val problems: List<String>)

/**
 * The builder of a dossier.
 *
 * The builder turns the authored contract and the authored files into the tree of the
 * dossier, and it refuses a draft whose content does not agree with the contract that
 * declares it. The refusal happens before anything is written to the repository, so that
 * a task never carries a dossier that its own contract does not describe.
 */
class DossierBuilder {

    /**
     * Builds the tree of a dossier.
     *
     * @param contractText the authored contract.
     * @param files the authored files of the categories of the dossier, by their path.
     * @return the tree of the dossier, or the reasons why it could not be built.
     */
    fun build(contractText: String, files: Map<String, ByteArray>): DossierBuild {
        val problems = mutableListOf<String>()
        val contract = try {
            Btc12Contract.parse(contractText)
        } catch (expected: IllegalArgumentException) {
            return DossierBuild(null, listOf("The contract cannot be read: " + expected.message))
        }

        val categories = contract.categories
        for (name in DossierCategories.NAMES) {
            val declaration = categories[name] ?: continue
            val prefix = DossierCategories.prefixOf(name)
            for (declared in declaration.files) {
                val content = files[declared.path]
                if (content == null) {
                    problems += "The contract declares " + declared.path + ", which the draft does not hold."
                    continue
                }
                val held = DossierFile(declared.path, content)
                if (held.sha256 != declared.sha256) {
                    problems += "The digest of " + declared.path + " differs from the digest of the contract."
                }
                if (held.sizeBytes != declared.sizeBytes) {
                    problems += "The size of " + declared.path + " differs from the size of the contract."
                }
            }
            if (name != "context") {
                val actual = files.keys.filter { path -> path.startsWith(prefix) }
                val declared = declaration.files.map { file -> file.path }.toSet()
                for (path in actual.filterNot { declared.contains(it) }) {
                    problems += "The draft holds " + path + ", which the contract does not declare."
                }
            }
        }
        for (path in files.keys) {
            if (!path.startsWith(V31.DOSSIER_NAMESPACE)) {
                problems += "The file " + path + " lies outside the dossier."
            }
        }
        if (problems.isNotEmpty()) {
            return DossierBuild(null, problems)
        }

        val content = files.toMutableMap()
        content[V31.CONTRACT_PATH] = contractText.toByteArray(Charsets.UTF_8)
        return DossierBuild(DossierTree.of(content), emptyList())
    }
}
