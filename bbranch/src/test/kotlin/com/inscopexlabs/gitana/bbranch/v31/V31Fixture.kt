package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.dossier.ContextManifest
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeInput

/**
 * A valid dossier of a POC v3.1 task.
 *
 * The fixture is built the way a task is built: the content of the dossier comes first,
 * then the contract that declares it, then the file that holds the contract. The digests
 * that the contract declares are therefore the digests of the content that is really there.
 */
object V31Fixture {

    /** The double quote, so that a test can name a field without escaping it. */
    val QUOTE: String = 34.toChar().toString()

    /** The identifier of the task of the fixture. */
    const val TASK_ID: String = "task-k9m2p4q7x1"

    /** The branch of the task of the fixture. */
    const val BRANCH: String = "task/task-k9m2p4q7x1"

    /** The revision that the task of the fixture is based on. */
    const val BASE_SHA: String = "a52053232509f76c875eb3d2733c639f3e340319"

    /** The identity of the tree of the fixture. */
    const val TREE_SHA: String = "b52053232509f76c875eb3d2733c639f3e340319"

    /** The moment of the freeze of the fixture. */
    const val FROZEN_AT: String = "2026-12-08T12:00:00Z"

    /** The content of the specification of the fixture. */
    val specContent: String = "# Specification\n\nThe task repairs the delivery gate of the v3.1 model.\n"

    /** The content of the checkable invariant of the fixture. */
    val invariantContent: String = "# Gate\n\nThe gate refuses a push to another response branch.\n"

    /** The content of the instructions of the fixture. */
    val instructionsContent: String = "# Instructions\n\nWork in the response branch that the operator assigns.\n"

    /** The content of the policy of the fixture. */
    val policyContent: String = "# Policy\n\nThe agent may not merge and may not change the policy.\n"

    /** The content of the captured context of the fixture. */
    val contextContent: String = "endpoint: /v1/tasks\n"

    /** The content of the handoff of the fixture. */
    val handoffContent: String = "# Handoff\n\nRepair the delivery gate in the response branch.\n"

    /** The identifier of the assignment of the handoff of the fixture. */
    const val ASSIGNMENT_ID: String = "asgn-8d4e2f1a9c"

    private fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    private fun digest(text: String): String = sha256Hex(bytes(text))

    /** The manifest of the fixture. */
    fun manifestText(): String = """
        manifest_version: 1
        entries:
          - id: "ctx-001"
            kind: "file"
            resolution: "captured"
            required: true
            path: ".build-branch/dossier/context/files/api.yaml"
            sha256: "${digest(contextContent)}"
            size_bytes: ${contextContent.toByteArray(Charsets.UTF_8).size}
            rationale: "The endpoint contract that the task must not break."
    """.trimIndent() + "\n"

    /** The contract of the fixture. */
    fun contractText(): String = """
        contract:
          name: "build-task"
          version: "1.3"
          created_by: "github:9876543:octocat"
          created_at: "2026-12-08T10:00:00Z"
          profile: "dossier"
        task:
          task_id: "$TASK_ID"
          title: "Repair the delivery gate"
          objective: "The delivery gate must refuse a delivery that carries the dossier namespace."
          description: "The task repairs the gate of the v3.1 model."
          success_criteria:
            - "The gate refuses a delivery that carries the dossier namespace."
        repository:
          provider: "github"
          repository: "inscope-xlabs/gitana"
          repository_id: "github:813161304"
          branch: "$BRANCH"
          base_sha: "$BASE_SHA"
          target_branch: "main"
          template_revision: "build-branch-dossier/3.1"
        inputs:
          - id: "ctx-001"
            path: ".build-branch/dossier/context/files/api.yaml"
            media_type: "text/yaml"
            trust: "untrusted"
            digest: "${digest(contextContent)}"
        policy:
          approved_write_paths:
            - "bbranch/src/main/kotlin/"
          denied_paths:
            - ".git/"
            - ".github/workflows/"
            - ".bbranch/"
            - ".build-branch/"
          protected_actions:
            - "merge"
            - "bypass_checks"
            - "change_policy"
        execution:
          max_duration_seconds: 7200
          max_attempts: 3
        delivery:
          mode: "pull_request"
          transport:
            allowed: ["unified_diff_v1"]
            preferred: "unified_diff_v1"
            fallback_order: ["unified_diff_v1"]
          reports_schema: "exit-report/v1"
          required_artifacts:
            - path: "bbranch/src/main/kotlin/Gate.kt"
              media_type: "text/x-kotlin"
              required: true
          limits:
            max_total_bytes: 10485760
            max_patch_bytes: 2097152
            max_patch_files: 40
          archive_before_cleanup: true
        dependencies:
          requires: []
        budgets:
          dossier_bytes_total: ${Budgets.DEFAULT.dossierBytesTotal}
          spec_bytes: ${Budgets.DEFAULT.specBytes}
          instructions_bytes: ${Budgets.DEFAULT.instructionsBytes}
          policy_bytes: ${Budgets.DEFAULT.policyBytes}
          invariants_bytes: ${Budgets.DEFAULT.invariantsBytes}
          context_bytes_total: ${Budgets.DEFAULT.contextBytesTotal}
          context_entry_bytes_max: ${Budgets.DEFAULT.contextEntryBytesMax}
          context_entries_max: ${Budgets.DEFAULT.contextEntriesMax}
          handoff_tokens: ${Budgets.DEFAULT.handoffTokens}
          handoff_bytes_max: ${Budgets.DEFAULT.handoffBytesMax}
          report_bytes_max: ${Budgets.DEFAULT.reportBytesMax}
          deliverables_bytes: ${Budgets.DEFAULT.deliverablesBytes}
        dossier:
          namespace: ".build-branch/dossier/"
          categories:
            spec:
              status: "applicable"
              files:
                - path: ".build-branch/dossier/spec/spec.md"
                  sha256: "${digest(specContent)}"
                  size_bytes: ${specContent.toByteArray(Charsets.UTF_8).size}
            invariants_checkable:
              status: "applicable"
              files:
                - path: ".build-branch/dossier/invariants/checkable/gate.md"
                  sha256: "${digest(invariantContent)}"
                  size_bytes: ${invariantContent.toByteArray(Charsets.UTF_8).size}
            invariants_prose:
              status: "not_applicable"
            instructions:
              status: "applicable"
              files:
                - path: ".build-branch/dossier/instructions/instructions.md"
                  sha256: "${digest(instructionsContent)}"
                  size_bytes: ${instructionsContent.toByteArray(Charsets.UTF_8).size}
            policy:
              status: "applicable"
              files:
                - path: ".build-branch/dossier/policy/policy.md"
                  sha256: "${digest(policyContent)}"
                  size_bytes: ${policyContent.toByteArray(Charsets.UTF_8).size}
            context:
              status: "applicable"
              manifest_path: ".build-branch/dossier/context/MANIFEST.yaml"
        context:
          self_contained: true
        acceptance:
          checkable_invariants:
            - id: "inv-gate-1"
              path: ".build-branch/dossier/invariants/checkable/gate.md"
              version: "1.0"
              sha256: "${digest(invariantContent)}"
          criteria:
            - "The gate refuses a delivery that carries the dossier namespace."
          target_paths:
            - "bbranch/src/main/kotlin/"
    """.trimIndent() + "\n"

    /** The files of the dossier of the fixture, without the contract itself. */
    fun dossierContent(): Map<String, ByteArray> {
        val handoffDigest = digest(handoffContent) + "  " + ASSIGNMENT_ID + ".md\n"
        return mapOf(
            ".build-branch/dossier/spec/spec.md" to bytes(specContent),
            ".build-branch/dossier/invariants/checkable/gate.md" to bytes(invariantContent),
            ".build-branch/dossier/instructions/instructions.md" to bytes(instructionsContent),
            ".build-branch/dossier/policy/policy.md" to bytes(policyContent),
            ".build-branch/dossier/context/MANIFEST.yaml" to bytes(manifestText()),
            ".build-branch/dossier/context/files/api.yaml" to bytes(contextContent),
            ".build-branch/dossier/handoff/" + ASSIGNMENT_ID + ".md" to bytes(handoffContent),
            ".build-branch/dossier/handoff/" + ASSIGNMENT_ID + ".sha256" to bytes(handoffDigest),
        )
    }

    /** The dossier of the fixture, with the contract in it. */
    fun dossier(): DossierTree {
        val content = dossierContent().toMutableMap()
        content[V31.CONTRACT_PATH] = bytes(contractText())
        return DossierTree.of(content)
    }

    /** The contract of the fixture. */
    fun contract(): Btc12Contract = Btc12Contract.parse(contractText())

    /** The manifest of the fixture. */
    fun manifest(): ContextManifest = ContextManifest.parse(manifestText())

    /** The input of the freeze gate for the fixture. */
    fun freezeInput(): FreezeInput = FreezeInput(
        contract = contract(),
        dossier = dossier(),
        manifest = manifest(),
        dossierTreeSha = TREE_SHA,
        frozenAt = FROZEN_AT,
    )
}
