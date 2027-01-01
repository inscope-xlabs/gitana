package com.inscopexlabs.gitana.bbranch.task

import com.inscopexlabs.gitana.bbranch.model.BuildBranchTask
import com.inscopexlabs.gitana.bbranch.rorg.BbranchAccessInstructions

/**
 * Builds the handoff prompt that the operator copies and gives to an external agent.
 *
 * The prompt is an instruction, not an enforcement boundary. The prompt never contains the
 * GitHub token of the app, and the app independently validates the paths the agent used
 * (POC plan, section 3).
 *
 * Phase 7: when [rorgAccess] is supplied, a dedicated RORG read section is appended. A direct
 * grant token is never written into the prompt; the operator delivers it separately. A link
 * URL may be included (`ADD-RORG-002`). Existing write / patch delivery stays independent.
 */
class AgentPromptBuilder {

    /**
     * Returns the complete handoff prompt for [task].
     *
     * @param rorgAccess optional Phase 7 RORG access instructions. When null, no RORG
     *   section is added.
     */
    fun build(task: BuildBranchTask, rorgAccess: BbranchAccessInstructions? = null): String {
        val builder = StringBuilder()
        builder.appendLine("# Build Branch task")
        builder.appendLine()
        builder.appendLine("You are executing one task of a Build Branch workspace.")
        builder.appendLine()
        builder.appendLine("## Where the task lives")
        builder.appendLine("- Repository: " + task.repository.fullName)
        builder.appendLine("- Branch: " + task.branch)
        builder.appendLine("- Base commit SHA: " + task.baseCommitSha)
        builder.appendLine("- Task contract: " + task.contractPath)
        builder.appendLine("- Task instructions: " + task.instructionPath)
        builder.appendLine()
        builder.appendLine("## What to do")
        builder.appendLine(task.objective)
        builder.appendLine()
        builder.appendLine("## What to produce")
        builder.appendLine("- Write exactly one file: " + task.outputPath)
        builder.appendLine("- Write nothing else, and write nowhere else.")
        builder.appendLine()
        if (rorgAccess != null) {
            appendRorgSection(builder, rorgAccess)
        }
        builder.appendLine("## Rules")
        builder.appendLine("- Commit and push the output file to the branch " + task.branch + ".")
        builder.appendLine("- Do not merge, do not delete the branch, do not change the base branch.")
        builder.appendLine("- Do not modify " + task.contractPath + " or " + task.instructionPath + ".")
        builder.appendLine("- Do not merge, rebase or force push any other branch.")
        if (rorgAccess != null) {
            builder.appendLine("- Use RORG for repository **reads**. Do not request a GitHub PAT from the operator.")
            builder.appendLine("- Use your own credentials only for the **write** (commit and push) step, if required.")
        } else {
            builder.appendLine("- Use your own GitHub credentials. Never ask for the credentials of the app.")
        }
        builder.appendLine()
        builder.appendLine("## When you are done")
        builder.appendLine("- Leave the output file committed on the branch. The app collects it from there.")
        return builder.toString()
    }

    fun formatRorgAccessBlock(access: BbranchAccessInstructions): String {
        val builder = StringBuilder()
        appendRorgSection(builder, access)
        return builder.toString().trimEnd()
    }

    private fun appendRorgSection(builder: StringBuilder, access: BbranchAccessInstructions) {
        builder.appendLine("## Repository read access (RORG)")
        builder.appendLine("- Gateway: " + access.gatewayBaseUrl)
        builder.appendLine("- Gateway ID: " + access.gatewayId)
        builder.appendLine("- Grant ID: " + access.grantId)
        builder.appendLine("- Canonical repository: " + access.canonicalRepoId)
        builder.appendLine("- Repository URL: " + access.repositoryUrl)
        builder.appendLine("- Base commit SHA (immutable): " + access.baseSha)
        builder.appendLine("- Permitted paths: " + access.allowedPaths.joinToString(", "))
        builder.appendLine("- Route mode: " + access.routeMode)
        builder.appendLine("- Grant expires at: " + access.expiresAtIso)
        builder.appendLine()
        builder.appendLine("### Retrieval")
        for (line in access.retrievalGuidance.lines()) {
            builder.appendLine(line)
        }
        builder.appendLine()
        builder.appendLine("### If you cannot use this")
        builder.appendLine("- Cannot set an Authorization header: ask the operator for a link-mode grant.")
        builder.appendLine("- No network access: ask the operator to paste the files (paste mode). If you cannot receive text either, stop and say so.")
        builder.appendLine()
        builder.appendLine("### Primary endpoints")
        for (endpoint in access.primaryEndpoints) {
            builder.appendLine("- " + endpoint)
        }
        if (access.routeMode == "direct") {
            builder.appendLine()
            builder.appendLine("### Grant token")
            builder.appendLine("The token is not in this prompt. Wait for the operator to supply it through a protected channel.")
        }
        if (access.routeMode == "link" && !access.linkBaseUrl.isNullOrBlank()) {
            builder.appendLine()
            builder.appendLine("### Link base URL (sensitive — do not log or share)")
            builder.appendLine(access.linkBaseUrl)
        }
        builder.appendLine()
    }

    /**
     * Returns the machine readable task contract that is written to the task file.
     *
     * The contract carries the identifiers, the repository reference, the immutable policy
     * and the delivery mode of the task (spec v3, section 4).
     */
    fun buildTaskContract(task: BuildBranchTask): String {
        val builder = StringBuilder()
        builder.appendLine("{")
        builder.appendLine("  " + quote("contract") + ": {")
        builder.appendLine("    " + quote("name") + ": " + quote("build-task") + ",")
        builder.appendLine("    " + quote("version") + ": " + quote("1.0"))
        builder.appendLine("  },")
        builder.appendLine("  " + quote("task") + ": {")
        builder.appendLine("    " + quote("task_id") + ": " + quote(task.taskId) + ",")
        builder.appendLine("    " + quote("execution_id") + ": " + quote(task.executionId) + ",")
        builder.appendLine("    " + quote("title") + ": " + quote(task.title) + ",")
        builder.appendLine("    " + quote("objective") + ": " + quote(task.objective) + ",")
        builder.appendLine("    " + quote("success_criteria") + ": [")
        builder.appendLine("      " + quote("The expected output file exists under the task output directory."))
        builder.appendLine("    ]")
        builder.appendLine("  },")
        builder.appendLine("  " + quote("repository") + ": {")
        builder.appendLine("    " + quote("provider") + ": " + quote("github") + ",")
        builder.appendLine("    " + quote("repository") + ": " + quote(task.repository.fullName) + ",")
        builder.appendLine("    " + quote("branch") + ": " + quote(task.branch) + ",")
        builder.appendLine("    " + quote("base_revision") + ": " + quote(task.baseCommitSha))
        builder.appendLine("  },")
        builder.appendLine("  " + quote("policy") + ": {")
        builder.appendLine("    " + quote("approved_write_paths") + ": [" + quote(task.outputDirectory + "/") + "],")
        builder.appendLine("    " + quote("denied_paths") + ": [" +
            quote(task.contractPath) + ", " + quote(task.instructionPath) + "],")
        builder.appendLine("    " + quote("protected_actions") + ": [" +
            quote("merge") + ", " + quote("delete_branch") + ", " + quote("bypass_checks") + "]")
        builder.appendLine("  },")
        builder.appendLine("  " + quote("execution") + ": {")
        builder.appendLine("    " + quote("max_duration_seconds") + ": 7200,")
        builder.appendLine("    " + quote("max_attempts") + ": 1")
        builder.appendLine("  },")
        builder.appendLine("  " + quote("delivery") + ": {")
        builder.appendLine("    " + quote("mode") + ": " + quote("outputs_only") + ",")
        builder.appendLine("    " + quote("required_artifacts") + ": [" + quote(task.outputPath) + "],")
        builder.appendLine("    " + quote("archive_before_cleanup") + ": true")
        builder.appendLine("  }")
        builder.appendLine("}")
        return builder.toString()
    }

    /**
     * Returns the human readable instruction file that is written to the task branch.
     */
    fun buildTaskInstructions(task: BuildBranchTask): String {
        val builder = StringBuilder()
        builder.appendLine("# " + task.title)
        builder.appendLine()
        builder.appendLine(task.objective)
        builder.appendLine()
        builder.appendLine("- Task id: " + task.taskId)
        builder.appendLine("- Branch: " + task.branch)
        builder.appendLine("- Output file: " + task.outputPath)
        builder.appendLine()
        builder.appendLine("The app collects the output file from the branch. It does not merge, and it")
        builder.appendLine("deletes the branch only after the output was collected and verified.")
        return builder.toString()
    }

    /**
     * Returns the digest of the approved task contract.
     *
     * The digest is the integrity reference of the contract (spec v3, section 4.4). It is not
     * an access control mechanism.
     */
    fun digestOf(contract: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(contract.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun quote(value: String): String {
        val builder = StringBuilder()
        builder.append('"')
        for (character in value) {
            when {
                character == '"' -> builder.append(BACKSLASH).append('"')
                character == BACKSLASH -> builder.append(BACKSLASH).append(BACKSLASH)
                character == '\n' -> builder.append(BACKSLASH).append('n')
                character == '\r' -> builder.append(BACKSLASH).append('r')
                character == '\t' -> builder.append(BACKSLASH).append('t')
                character < ' ' -> {
                    builder.append(BACKSLASH).append('u')
                    builder.append(character.code.toString(16).padStart(4, '0'))
                }
                else -> builder.append(character)
            }
        }
        builder.append('"')
        return builder.toString()
    }

    private companion object {
        /** The backslash character, used to build the JSON escape sequences. */
        const val BACKSLASH: Char = 92.toChar()
    }
}
