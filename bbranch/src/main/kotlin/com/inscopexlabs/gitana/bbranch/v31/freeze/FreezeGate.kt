package com.inscopexlabs.gitana.bbranch.v31.freeze

import com.inscopexlabs.gitana.bbranch.contract.PathPolicy
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Validator
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.dossier.ContextManifest
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierCategories
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord
import com.inscopexlabs.gitana.bbranch.v31.tokenCount

/**
 * One failure of the freeze gate.
 *
 * @property gate the gate that refused, written as F1 to F10.
 * @property code the stable code of the failure.
 * @property message what is wrong.
 */
data class FreezeFailure(val gate: String, val code: String, val message: String)

/**
 * What the freeze gate reads.
 *
 * @property contract the contract of the task.
 * @property dossier the files that the task branch holds under the dossier namespace.
 * @property manifest the context manifest of the dossier, when the context category applies.
 * @property dossierTreeSha the identity of the dossier tree in the repository.
 * @property frozenAt the moment of the freeze.
 */
data class FreezeInput(
    val contract: Btc12Contract,
    val dossier: DossierTree,
    val manifest: ContextManifest?,
    val dossierTreeSha: String?,
    val frozenAt: String,
    val secretScanStatus: SecretScanStatus = SecretScanStatus.CLEAN,
)

/**
 * What the freeze gate decides.
 *
 * @property failures the failures of the freeze; an empty list means that the freeze passed.
 * @property baseline the trusted baseline record, when the freeze passed.
 */
data class FreezeOutcome(
    val failures: List<FreezeFailure>,
    val baseline: TaskBaselineRecord?,
) {

    /** Whether the dossier may be frozen. */
    val passed: Boolean get() = failures.isEmpty()

    /** The gates that refused. */
    val failedGates: List<String> get() = failures.map { failure -> failure.gate }.distinct()
}

/**
 * The freeze gate of the dossier.
 *
 * The gate is the trust boundary of Phase 1. It reads the dossier that the task branch
 * holds and decides whether that dossier may be frozen. Every check fails closed: a
 * missing, invalid, unverifiable or ambiguous fact is a refusal, never a pass with a note.
 *
 * The checks are the ones of section 3.5 of the addendum:
 *
 * - F1 the contract satisfies the normative schema and the cross field rules.
 * - F2 the digests of the contract and of the manifest are computed and recorded.
 * - F3 the declared categories are complete and the dossier holds nothing else.
 * - F4 every budget exists and the content is within every applicable limit.
 * - F5 every context entry carries its rationale and its provenance, and the captured
 *   content is present and verified.
 * - F6 the task is self contained only when the manifest and the content prove it.
 * - F7 every checkable invariant resolves to a valid, versioned check.
 * - F8 every path of the dossier normalises inside the dossier root.
 * - F9 the handoff is rendered deterministically and its hash is recorded.
 * - F10 no prohibited credential material is present.
 */
object FreezeGate {

    /** The identifiers of the checks. */
    const val F1: String = "F1"
    const val F2: String = "F2"
    const val F3: String = "F3"
    const val F4: String = "F4"
    const val F5: String = "F5"
    const val F6: String = "F6"
    const val F7: String = "F7"
    const val F8: String = "F8"
    const val F9: String = "F9"
    const val F10: String = "F10"

    /** The pattern of the digest file that accompanies a handoff. */
    private val HANDOFF_DIGEST = Regex("^[0-9a-f]{64}  asgn-[a-z0-9]{10,32}\\.md\n$")

    /** The pattern of the version of a checkable invariant. */
    private val INVARIANT_VERSION = Regex("^[0-9]+\\.[0-9]+(\\.[0-9]+)?$")

    /**
     * Decides whether a dossier may be frozen.
     *
     * @return the outcome of the freeze; the baseline record is present only when the
     *   freeze passed.
     */
    fun evaluate(input: FreezeInput): FreezeOutcome {
        val failures = mutableListOf<FreezeFailure>()
        failures += checkF1(input)
        failures += checkF2(input)
        failures += checkF3(input)
        failures += checkF4(input)
        failures += checkF5(input)
        failures += checkF6(input)
        failures += checkF7(input)
        failures += checkF8(input)
        failures += checkF9(input)
        failures += checkF10(input)
        if (failures.isNotEmpty()) {
            return FreezeOutcome(failures, null)
        }
        val baseline = buildBaseline(input)
            ?: return FreezeOutcome(
                listOf(FreezeFailure(F2, "BASELINE_INCOMPLETE", "The baseline record cannot be written.")),
                null,
            )
        return FreezeOutcome(emptyList(), baseline)
    }

    /** F1: the contract satisfies the schema and the cross field rules. */
    private fun checkF1(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        if (input.contract.version != V31.CONTRACT_VERSION) {
            // A 1.2 task opens read-only; a new freeze is written in the current version (P2.7).
            failures += FreezeFailure(
                F1,
                "LEGACY_CONTRACT_VERSION",
                "contract.version: Only BTC " + V31.CONTRACT_VERSION + " can be frozen; a task on an older version opens read-only.",
            )
        }
        failures += Btc12Validator.validate(input.contract).map { issue ->
            FreezeFailure(F1, issue.code.name, issue.field + ": " + issue.message)
        }
        return failures
    }

    /** F2: the digests are computed and the identity of the tree is known. */
    private fun checkF2(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        if (input.dossierTreeSha == null || input.dossierTreeSha.isBlank()) {
            failures += FreezeFailure(
                F2,
                "TREE_IDENTITY_UNKNOWN",
                "The identity of the dossier tree is unknown, so the freeze cannot record it.",
            )
        }
        if (input.contract.contractSha.length != 64) {
            failures += FreezeFailure(F2, "CONTRACT_DIGEST_INVALID", "The digest of the contract is not a digest.")
        }
        val manifestSha = input.manifest?.manifestSha
        if (manifestSha != null && manifestSha.length != 64) {
            failures += FreezeFailure(F2, "MANIFEST_DIGEST_INVALID", "The digest of the manifest is not a digest.")
        }
        return failures
    }

    /** F3: the declared categories are complete and the dossier holds nothing else. */
    private fun checkF3(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        val contract = input.contract
        if (input.dossier.file(V31.CONTRACT_PATH) == null) {
            failures += FreezeFailure(
                F3,
                "CONTRACT_MISSING",
                "The dossier holds no contract at " + V31.CONTRACT_PATH + ".",
            )
        }
        val categories = contract.categories
        for (name in DossierCategories.NAMES) {
            val declaration = categories[name] ?: continue
            val prefix = DossierCategories.prefixOf(name)
            val actual = input.dossier.filesUnder(prefix).map { file -> file.path }.sorted()
            when (declaration.status) {
                "applicable" -> {
                    if (name == "context") {
                        if (input.dossier.file(V31.MANIFEST_PATH) == null) {
                            failures += FreezeFailure(
                                F3,
                                "MANIFEST_MISSING",
                                "The context category is applicable but the dossier holds no manifest.",
                            )
                        }
                    } else {
                        if (actual.isEmpty()) {
                            failures += FreezeFailure(
                                F3,
                                "CATEGORY_EMPTY",
                                "The category " + name + " is applicable but holds no file.",
                            )
                        }
                        val declared = declaration.files.map { file -> file.path }.sorted()
                        for (path in declared.filterNot { actual.contains(it) }) {
                            failures += FreezeFailure(
                                F3,
                                "DECLARED_FILE_MISSING",
                                "The contract declares " + path + ", which the dossier does not hold.",
                            )
                        }
                        for (path in actual.filterNot { declared.contains(it) }) {
                            failures += FreezeFailure(
                                F3,
                                "UNDECLARED_FILE_PRESENT",
                                "The dossier holds " + path + ", which the contract does not declare.",
                            )
                        }
                        for (file in declaration.files) {
                            val held = input.dossier.file(file.path) ?: continue
                            if (held.sha256 != file.sha256) {
                                failures += FreezeFailure(
                                    F3,
                                    "DECLARED_DIGEST_MISMATCH",
                                    "The digest of " + file.path + " differs from the declared digest.",
                                )
                            }
                            if (held.sizeBytes != file.sizeBytes) {
                                failures += FreezeFailure(
                                    F3,
                                    "DECLARED_SIZE_MISMATCH",
                                    "The size of " + file.path + " differs from the declared size.",
                                )
                            }
                        }
                    }
                }

                "not_applicable" -> if (actual.isNotEmpty()) {
                    failures += FreezeFailure(
                        F3,
                        "CATEGORY_PRESENT",
                        "The category " + name + " does not apply but the dossier holds files for it.",
                    )
                }

                "explicitly_empty" -> if (actual.isNotEmpty()) {
                    failures += FreezeFailure(
                        F3,
                        "CATEGORY_PRESENT",
                        "The category " + name + " is declared empty but the dossier holds files for it.",
                    )
                }

                else -> failures += FreezeFailure(
                    F3,
                    "CATEGORY_UNKNOWN",
                    "The category " + name + " has the unknown status " + declaration.status + ".",
                )
            }
        }
        // The handoff is part of the dossier but it is not a declared category of the
        // contract, so it is not in the list of the declared categories.
        val known = DossierCategories.NAMES.map { name -> DossierCategories.prefixOf(name) } +
            listOf(DossierCategories.HANDOFF)
        for (file in input.dossier.files) {
            val inside = known.any { prefix -> file.path.startsWith(prefix) }
            if (!inside && file.path != V31.CONTRACT_PATH) {
                failures += FreezeFailure(
                    F3,
                    "FILE_OUTSIDE_CATEGORY",
                    "The file " + file.path + " belongs to no declared category.",
                )
            }
        }
        return failures
    }

    /** F4: the content is within every applicable budget. */
    private fun checkF4(input: FreezeInput): List<FreezeFailure> {
        val budgets = input.contract.budgets
            ?: return listOf(FreezeFailure(F4, "BUDGETS_MISSING", "The contract declares no budgets."))
        val failures = mutableListOf<FreezeFailure>()

        fun measure(prefix: String, limit: Int, name: String) {
            val actual = input.dossier.totalBytes(prefix)
            if (actual > limit) {
                failures += FreezeFailure(
                    F4,
                    "BUDGET_EXCEEDED",
                    "The category " + name + " holds " + actual + " bytes but the budget allows " + limit + ".",
                )
            }
        }

        measure(DossierCategories.SPEC, budgets.specBytes, "spec")
        measure(DossierCategories.INSTRUCTIONS, budgets.instructionsBytes, "instructions")
        measure(DossierCategories.POLICY, budgets.policyBytes, "policy")
        measure(DossierCategories.INVARIANTS, budgets.invariantsBytes, "invariants")
        measure(DossierCategories.CONTEXT, budgets.contextBytesTotal, "context")

        val total = input.dossier.files.sumOf { file -> file.sizeBytes }
        if (total > budgets.dossierBytesTotal) {
            failures += FreezeFailure(
                F4,
                "BUDGET_EXCEEDED",
                "The dossier holds " + total + " bytes but the budget allows " + budgets.dossierBytesTotal + ".",
            )
        }

        val largest = input.dossier.filesUnder(DossierCategories.CONTEXT_FILES)
            .maxOfOrNull { file -> file.sizeBytes } ?: 0
        if (largest > budgets.contextEntryBytesMax) {
            failures += FreezeFailure(
                F4,
                "BUDGET_EXCEEDED",
                "The largest context entry holds " + largest + " bytes but the budget allows " +
                    budgets.contextEntryBytesMax + ".",
            )
        }

        val entries = input.manifest?.entries?.size ?: 0
        if (entries > budgets.contextEntriesMax) {
            failures += FreezeFailure(
                F4,
                "BUDGET_EXCEEDED",
                "The manifest holds " + entries + " entries but the budget allows " +
                    budgets.contextEntriesMax + ".",
            )
        }

        for (file in input.dossier.filesUnder(DossierCategories.HANDOFF)) {
            if (file.path.endsWith(".sha256")) {
                continue
            }
            if (file.sizeBytes > budgets.handoffBytesMax) {
                failures += FreezeFailure(
                    F4,
                    "BUDGET_EXCEEDED",
                    "The handoff " + file.path + " holds " + file.sizeBytes + " bytes but the budget allows " +
                        budgets.handoffBytesMax + ".",
                )
            }
            if (tokenCount(file.sizeBytes) > budgets.handoffTokens) {
                failures += FreezeFailure(
                    F4,
                    "BUDGET_EXCEEDED",
                    "The handoff " + file.path + " counts " + tokenCount(file.sizeBytes) +
                        " tokens but the budget allows " + budgets.handoffTokens + ".",
                )
            }
        }
        return failures
    }

    /** F5: the context entries carry their rationale and their verified content. */
    private fun checkF5(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        val status = input.contract.categories["context"]?.status
        if (status != "applicable") {
            return failures
        }
        val manifest = input.manifest
        if (manifest == null) {
            failures += FreezeFailure(F5, "MANIFEST_MISSING", "The context category is applicable but the dossier holds no manifest.")
            return failures
        }
        val declaredPath = input.contract.document.obj("dossier")?.obj("categories")?.obj("context")
            ?.string("manifest_path")
        if (declaredPath != null && declaredPath != V31.MANIFEST_PATH) {
            failures += FreezeFailure(
                F5,
                "MANIFEST_PATH_UNKNOWN",
                "The contract declares the manifest at " + declaredPath + ", which this version does not know.",
            )
        }
        for (entry in manifest.entries) {
            if (entry.rationale.isBlank()) {
                failures += FreezeFailure(
                    F5,
                    "RATIONALE_MISSING",
                    "The context entry " + entry.id + " carries no rationale.",
                )
            }
            if (entry.resolution == "captured") {
                val path = entry.path ?: entry.capturedPath
                if (path == null) {
                    failures += FreezeFailure(
                        F5,
                        "CONTEXT_PATH_MISSING",
                        "The context entry " + entry.id + " is captured but names no file.",
                    )
                    continue
                }
                if (!path.startsWith(DossierCategories.CONTEXT_FILES)) {
                    failures += FreezeFailure(
                        F5,
                        "CONTEXT_PATH_OUTSIDE",
                        "The captured content " + path + " lies outside the context files.",
                    )
                    continue
                }
                val file = input.dossier.file(path)
                if (file == null) {
                    failures += FreezeFailure(
                        F5,
                        "CONTEXT_FILE_MISSING",
                        "The captured content " + path + " is not in the dossier.",
                    )
                    continue
                }
                if (entry.sha256 == null || entry.sha256 != file.sha256) {
                    failures += FreezeFailure(
                        F5,
                        "CONTEXT_DIGEST_MISMATCH",
                        "The digest of " + path + " differs from the digest of the manifest.",
                    )
                }
                if (entry.sizeBytes == null || entry.sizeBytes != file.sizeBytes) {
                    failures += FreezeFailure(
                        F5,
                        "CONTEXT_SIZE_MISMATCH",
                        "The size of " + path + " differs from the size of the manifest.",
                    )
                }
            }
            if (entry.resolution == "unresolved" && entry.required) {
                failures += FreezeFailure(
                    F5,
                    "REQUIRED_REFERENCE_UNRESOLVED",
                    "The context entry " + entry.id + " is required but could not be resolved.",
                )
            }
        }
        for (input_ in input.contract.document.array("inputs") ?: emptyList()) {
            val block = input_.asObject() ?: continue
            val path = block.string("path") ?: continue
            val digest = block.string("digest")
            val captured = manifest.entries.firstOrNull { entry ->
                entry.resolution == "captured" && entry.kind == "file" && entry.path == path
            }
            if (captured == null) {
                failures += FreezeFailure(
                    F5,
                    "INPUT_NOT_CAPTURED",
                    "The input " + path + " is not a captured entry of the manifest.",
                )
                continue
            }
            if (digest != null && captured.sha256 != digest) {
                failures += FreezeFailure(
                    F5,
                    "INPUT_DIGEST_MISMATCH",
                    "The digest of the input " + path + " differs from the digest of the manifest.",
                )
            }
        }
        return failures
    }

    /** F6: the task is self contained only when the content proves it. */
    private fun checkF6(input: FreezeInput): List<FreezeFailure> {
        val claimed = input.contract.claimedSelfContained
        val derived = input.manifest?.derivedSelfContained(input.dossier) ?: true
        if (claimed == true && !derived) {
            return listOf(
                FreezeFailure(
                    F6,
                    "NOT_SELF_CONTAINED",
                    "The contract claims that the task is self contained, but the manifest and the " +
                        "captured content do not prove it.",
                ),
            )
        }
        return emptyList()
    }

    /** F7: every checkable invariant resolves to a valid, versioned check. */
    private fun checkF7(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        for (invariant in input.contract.checkableInvariants) {
            if (!invariant.path.startsWith(DossierCategories.INVARIANTS_CHECKABLE)) {
                failures += FreezeFailure(
                    F7,
                    "INVARIANT_OUTSIDE_CATEGORY",
                    "The invariant " + invariant.path + " does not lie in the checkable invariants.",
                )
                continue
            }
            if (!INVARIANT_VERSION.matches(invariant.version)) {
                failures += FreezeFailure(
                    F7,
                    "INVARIANT_VERSION_INVALID",
                    "The invariant " + invariant.path + " does not carry a versioned check.",
                )
            }
            val file = input.dossier.file(invariant.path)
            if (file == null) {
                failures += FreezeFailure(
                    F7,
                    "INVARIANT_MISSING",
                    "The invariant " + invariant.path + " is not in the dossier.",
                )
                continue
            }
            if (invariant.sha256 != null && invariant.sha256 != file.sha256) {
                failures += FreezeFailure(
                    F7,
                    "INVARIANT_DIGEST_MISMATCH",
                    "The digest of the invariant " + invariant.path + " differs from the declared digest.",
                )
            }
        }
        return failures
    }

    /** F8: every path of the dossier normalises inside the dossier root. */
    private fun checkF8(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        for (file in input.dossier.files) {
            val rejection = PathPolicy.rejectionReason(file.path)
            if (rejection != null) {
                failures += FreezeFailure(F8, "PATH_UNSAFE", "The path " + file.path + " is unsafe: " + rejection)
                continue
            }
            if (!file.path.startsWith(V31.DOSSIER_NAMESPACE)) {
                failures += FreezeFailure(
                    F8,
                    "PATH_OUTSIDE_DOSSIER",
                    "The path " + file.path + " lies outside the dossier.",
                )
            }
        }
        return failures
    }

    /** F9: the handoff is rendered deterministically and its hash is recorded. */
    private fun checkF9(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        val documents = input.dossier.filesUnder(DossierCategories.HANDOFF)
            .filter { file -> !file.path.endsWith(".sha256") }
        if (documents.isEmpty()) {
            failures += FreezeFailure(F9, "HANDOFF_MISSING", "The dossier holds no handoff.")
            return failures
        }
        for (document in documents) {
            val name = document.path.substringAfterLast('/')
            val digestName = name.removeSuffix(".md") + ".sha256"
            val digestFile = input.dossier.file(DossierCategories.HANDOFF + digestName)
            if (digestFile == null) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_DIGEST_MISSING",
                    "The handoff " + name + " carries no digest file.",
                )
                continue
            }
            val declared = String(digestFile.bytes, Charsets.UTF_8)
            if (!HANDOFF_DIGEST.matches(declared)) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_DIGEST_FORMAT",
                    "The digest file of " + name + " does not have the expected format.",
                )
            } else if (declared.substring(0, 64) != document.sha256) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_DIGEST_MISMATCH",
                    "The digest file of " + name + " does not match the handoff.",
                )
            }
            val rendered = String(document.bytes, Charsets.UTF_8)
            if (rendered.contains("\r")) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_NOT_LF",
                    "The handoff " + name + " does not use line feeds only.",
                )
            }
            if (!rendered.endsWith("\n") || rendered.endsWith("\n\n")) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_TRAILING_NEWLINE",
                    "The handoff " + name + " does not end with exactly one line feed.",
                )
            }
            if (rendered.lines().any { line -> line.endsWith(" ") || line.endsWith("\t") }) {
                failures += FreezeFailure(
                    F9,
                    "HANDOFF_TRAILING_SPACE",
                    "The handoff " + name + " holds a line with trailing white space.",
                )
            }
        }
        return failures
    }

    /** F10: no prohibited credential material is present. */
    private fun checkF10(input: FreezeInput): List<FreezeFailure> {
        val failures = mutableListOf<FreezeFailure>()
        if (input.secretScanStatus != SecretScanStatus.CLEAN) {
            failures += FreezeFailure(
                F10,
                "SECRET_SCANNER_NOT_CLEAN",
                "Secret scanner status is ${input.secretScanStatus.name}; failing closed.",
            )
        }
        for (file in input.dossier.files) {
            for (finding in SecretPreflight.scan(file.bytes)) {
                failures += FreezeFailure(
                    F10,
                    "SECRET_FOUND",
                    "The file " + file.path + " carries " + finding + ".",
                )
            }
        }
        for (finding in SecretPreflight.scan(input.contract.canonicalBytes)) {
            failures += FreezeFailure(F10, "SECRET_FOUND", "The contract carries " + finding + ".")
        }
        return failures
    }

    /** Writes the trusted baseline record of a frozen dossier. */
    private fun buildBaseline(input: FreezeInput): TaskBaselineRecord? {
        val contract = input.contract
        val taskId = contract.taskId ?: return null
        val repositoryId = contract.repositoryId ?: return null
        val repository = contract.repositorySlug ?: return null
        val baseSha = contract.baseSha ?: return null
        val createdBy = contract.createdBy ?: return null
        val createdAt = contract.createdAt ?: return null
        val treeSha = input.dossierTreeSha ?: return null
        val inventory = input.dossier.inventory()
        return TaskBaselineRecord(
            taskId = taskId,
            repositoryId = repositoryId,
            repository = repository,
            baseSha = baseSha,
            contractSchemaVersion = V31.CONTRACT_VERSION,
            contractSha = contract.contractSha,
            dossierManifestSha = input.manifest?.manifestSha ?: ContextManifest.EMPTY.manifestSha,
            dossierDigestSha = TaskBaselineRecord.dossierDigest(inventory),
            dossierFiles = inventory,
            dossierTreeSha = treeSha,
            taskBranch = V31.taskBranch(taskId),
            createdBy = createdBy,
            createdAt = createdAt,
            frozenAt = input.frozenAt,
            state = "frozen",
        )
    }
}
