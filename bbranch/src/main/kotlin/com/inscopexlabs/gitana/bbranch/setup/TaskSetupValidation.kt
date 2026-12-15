package com.inscopexlabs.gitana.bbranch.setup

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract
import com.inscopexlabs.gitana.bbranch.contract.ContractIssue
import com.inscopexlabs.gitana.bbranch.github.CredentialStatus

/**
 * One problem of the setup, as the wizard shows it.
 *
 * @property code the stable code of the problem.
 * @property field the field that carries the problem.
 * @property message what is wrong, in plain language.
 * @property fix what the operator can do about it.
 * @property step the step of the wizard that owns the field.
 * @property blocking true when the operator may not leave the step until it is fixed.
 */
data class SetupIssue(
    val code: String,
    val field: String,
    val message: String,
    val fix: String? = null,
    val step: SetupStep,
    val blocking: Boolean = true,
)

/**
 * The problems of the setup, and the step that owns each of them.
 *
 * The validation of the contract comes from stage 1; this file adds the checks that only
 * the wizard can make, because they are about the operator input and not about the
 * contract (addendum, stage 2).
 *
 * Standard 1, Stage 3: every problem of the setup is named and points at the step that
 * owns it, so that the operator never has to hunt for it.
 */
object TaskSetupValidation {

    /**
     * The problems of the draft.
     *
     * @param draft the draft of the operator.
     * @param hasToken true when a GitHub token is held in memory or saved.
     * @param contractIssues the problems that the validation of the contract found.
     * @param credentialStatus current Keystore credential lifecycle status.
     * @param hasUnsavedTokenInput true when the operator typed an unsaved replacement token.
     */
    fun issues(
        draft: TaskSetupDraft,
        hasToken: Boolean,
        contractIssues: List<ContractIssue>,
        credentialStatus: CredentialStatus = CredentialStatus.NO_SAVED_TOKEN,
        hasUnsavedTokenInput: Boolean = false,
    ): List<SetupIssue> {
        val issues = mutableListOf<SetupIssue>()
        issues += repositoryIssues(draft, hasToken, credentialStatus, hasUnsavedTokenInput)
        issues += taskIssues(draft)
        issues += capabilityIssues(draft)
        issues += contractIssues.map { it.toSetupIssue() }
        return issues
    }

    /** The problems that the step owns. */
    fun issuesIn(issues: List<SetupIssue>, step: SetupStep): List<SetupIssue> =
        issues.filter { it.step == step }

    /**
     * Reports whether the operator may leave the step.
     *
     * The step of the deliverables and the step of the capabilities have to be free of
     * problems, because they decide what the contract says.
     */
    fun canLeave(issues: List<SetupIssue>, step: SetupStep): Boolean =
        issuesIn(issues, step).none { it.blocking }

    /**
     * The problems of the contract, translated for the wizard.
     */
    private fun ContractIssue.toSetupIssue(): SetupIssue = SetupIssue(
        code = code.name,
        field = field,
        message = message,
        fix = fix,
        step = stepOfWireName(step),
    )

    private fun stepOfWireName(name: String?): SetupStep =
        SetupStep.entries.firstOrNull { it.wireName == name } ?: SetupStep.REVIEW

    private fun repositoryIssues(
        draft: TaskSetupDraft,
        hasToken: Boolean,
        credentialStatus: CredentialStatus,
        hasUnsavedTokenInput: Boolean,
    ): List<SetupIssue> {
        val issues = mutableListOf<SetupIssue>()
        if (draft.repository.isBlank()) {
            issues += SetupIssue(
                code = "REPOSITORY_MISSING",
                field = "repository",
                message = "The repository of the task is not filled in.",
                fix = "Write the repository as owner/name.",
                step = SetupStep.REPOSITORY,
            )
        } else if (draft.repositoryRef == null) {
            issues += SetupIssue(
                code = "REPOSITORY_MALFORMED",
                field = "repository",
                message = "The repository is not in the owner/name form.",
                fix = "Write the repository as owner/name, for example owner/name.",
                step = SetupStep.REPOSITORY,
            )
        }
        when {
            credentialStatus == CredentialStatus.LOADING && !hasToken -> {
                // Still reading encrypted storage on startup; avoid flashing a missing-token error.
            }

            credentialStatus == CredentialStatus.REJECTED_BY_GITHUB && !hasUnsavedTokenInput -> {
                issues += SetupIssue(
                    code = "TOKEN_REJECTED",
                    field = "token",
                    message = "GitHub rejected the credential (HTTP 401).",
                    fix = "Paste a valid GitHub token and save it, or remove the saved token.",
                    step = SetupStep.REPOSITORY,
                )
            }

            !hasToken && credentialStatus == CredentialStatus.UNREADABLE -> {
                issues += SetupIssue(
                    code = "TOKEN_UNREADABLE",
                    field = "token",
                    message = "The saved GitHub token could not be decrypted.",
                    fix = "Paste your GitHub token and save it to replace the unreadable credential, or remove the saved token.",
                    step = SetupStep.REPOSITORY,
                )
            }

            !hasToken -> {
                issues += SetupIssue(
                    code = "TOKEN_MISSING",
                    field = "token",
                    message = "No GitHub token is set.",
                    fix = "Paste your GitHub token. It stays in memory for this session unless you choose Save token to encrypt it on this device.",
                    step = SetupStep.REPOSITORY,
                )
            }
        }
        return issues
    }

    private fun taskIssues(draft: TaskSetupDraft): List<SetupIssue> {
        val issues = mutableListOf<SetupIssue>()
        if (draft.title.isBlank()) {
            issues += SetupIssue(
                code = "TITLE_MISSING",
                field = "title",
                message = "The task has no title.",
                fix = "Write a short title, so that the task is recognisable in the list.",
                step = SetupStep.TASK,
            )
        }
        if (draft.objective.isBlank()) {
            issues += SetupIssue(
                code = "OBJECTIVE_MISSING",
                field = "objective",
                message = "The task has no objective.",
                fix = "Write what the agent has to achieve. The objective is handed to the agent as it is.",
                step = SetupStep.TASK,
            )
        }
        return issues
    }

    private fun capabilityIssues(draft: TaskSetupDraft): List<SetupIssue> {
        if (draft.capability.supported) {
            return emptyList()
        }
        return listOf(
            SetupIssue(
                code = "CAPABILITY_NOT_SUPPORTED",
                field = "capability",
                message = "An agent that writes files but cannot use git cannot be delivered yet.",
                fix = "Choose what the agent can do, or choose that you do not know.",
                step = SetupStep.CAPABILITIES,
            ),
        )
    }
}
