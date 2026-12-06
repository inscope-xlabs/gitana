package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.BuildTaskContract

/**
 * The builder of the correction prompt.
 *
 * Every refusal of the delivery becomes one line that the operator can copy and give to
 * the agent (addendum, stage 4: "Remove `outputs/result.md` (not declared). Add
 * `config/hello.yaml`.").
 */
object CorrectionPromptBuilder {

    /**
     * The prompt that fixes the refusals of [outcome].
     *
     * @param outcome the result of the check of the delivery.
     * @param contract the contract of the task.
     */
    fun build(outcome: DeliveryOutcome, contract: BuildTaskContract): String {
        val declared = contract.delivery.requiredArtifacts.map { it.path }.toSet()
        val lines = mutableListOf<String>()
        lines += "The delivery was refused. Here is what has to change:"
        lines += ""
        outcome.rejections.forEach { rejection ->
            lines += lineFor(rejection, declared, contract)
        }
        lines += ""
        lines += "Reply with the envelope only, and keep the same contract digest " + contract.digest() + "."
        return lines.joinToString("\n")
    }

    /**
     * The one line that fixes one refusal.
     */
    private fun lineFor(
        rejection: DeliveryRejection,
        declared: Set<String>,
        contract: BuildTaskContract,
    ): String = when (rejection.code) {
        DeliveryRejectionCode.REJECTED_MALFORMED ->
            "Answer with the envelope in the exact shape that was asked for, and with nothing else."

        DeliveryRejectionCode.REJECTED_CONTRACT_MISMATCH ->
            when {
                rejection.path != null && rejection.path in declared ->
                    "Add " + rejection.path + "."

                rejection.path != null ->
                    "Remove " + rejection.path + " (not declared)."

                else ->
                    "Use the contract digest " + contract.digest() +
                        " and the task id " + contract.task.taskId + "."
            }

        DeliveryRejectionCode.REJECTED_PATH_UNSAFE ->
            "Move " + (rejection.path ?: "the file") + " out of the location that is not allowed."

        DeliveryRejectionCode.REJECTED_TOO_LARGE ->
            "Make " + (rejection.path ?: "the delivery") + " smaller."

        DeliveryRejectionCode.REJECTED_HASH_MISMATCH ->
            "Send the real content of " + (rejection.path ?: "the file") +
                "; the digest does not match what was declared."

        DeliveryRejectionCode.REJECTED_VALIDATION_FAILED ->
            "Fix " + (rejection.path ?: "the file") + ": " + rejection.message +
                (rejection.line?.let { " (line " + it + ")" } ?: "")
    }
}
