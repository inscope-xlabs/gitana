// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/ValidatedTask.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.task.contract.TaskContract
import com.inscopexlabs.gitana.task.contract.TaskIssue
import com.inscopexlabs.gitana.task.contract.TaskIssueCode

/**
 * A [TaskContract] that passed [TaskContract.validate]. It is the only task input from which
 * a Session Plan may be built (plan task S1; v2 §8.5, `RTB-D19`): the constructor is private,
 * so an instance cannot exist for a contract that was not checked.
 *
 * Holding one grants no approval and no authority. The contract's collections must not be
 * mutated after construction; obtain a fresh instance from [TaskIntake.current] before use so
 * that the contract is checked again.
 */
class ValidatedTask private constructor(val contract: TaskContract) {

    val taskId: String = contract.core.taskId
    val revision: Int = contract.core.revision

    /** Omits task content so that it is not copied into logs. */
    override fun toString(): String = "ValidatedTask(taskId=$taskId, revision=$revision)"

    internal sealed class Check {
        data class Passed(val task: ValidatedTask) : Check()
        data class Failed(val issues: List<TaskIssue>) : Check()
    }

    internal companion object {
        /** Validates [contract]. Fails closed: a validation that throws is a failure. */
        fun check(contract: TaskContract): Check =
            try {
                val issues = contract.validate()
                if (issues.isEmpty()) Check.Passed(ValidatedTask(contract)) else Check.Failed(issues)
            } catch (e: Exception) {
                Check.Failed(
                    listOf(
                        TaskIssue(
                            TaskIssueCode.EXTENSION_FAILURE,
                            "extension",
                            "Validation failed: ${e.javaClass.simpleName}.",
                        ),
                    ),
                )
            }
    }
}
