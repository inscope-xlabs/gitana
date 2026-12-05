// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionPlan.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import java.security.MessageDigest
import java.util.Collections

/** The path an agent will use: local loopback (Path A) or the trusted relay (Path B). */
enum class PlanChannel(val wireName: String) {
    LOCAL("local"),
    RELAY("relay"),
}

/** One ordered step of the plan. Each step names the operation it covers. */
data class PlanStep(val operation: ToolOperation)

/** Per-session ceilings. A plan may lower a value below the maximum, never raise it. */
data class PlanLimits(
    /** Agent mutation requests (`DV-RTB-SESSION-MUTATIONS-MAX`, `RTB-D20`). */
    val maxMutations: Int = MAX_MUTATIONS,
    /** Navigation commands (plan task E7). */
    val maxCommands: Int = MAX_COMMANDS,
    /** Draft size in bytes (plan task E7). */
    val maxDraftBytes: Int = MAX_DRAFT_BYTES,
) {
    companion object {
        const val MAX_MUTATIONS = 20
        const val MAX_COMMANDS = 512
        const val MAX_DRAFT_BYTES = 64 * 1024

        /** Initial session lifetime (`DV-RTB-SESSION-LIFETIME-S`); extensions are S4. */
        const val MAX_LIFETIME_SECONDS = 7_200L
    }
}

/**
 * The operator's choices for a plan. A null value takes the default derived from the task,
 * so a valid task is all that is needed to start (`RTB-D19`).
 *
 * @property baseBranch defaults to the repository's default branch.
 * @property operations defaults to every operation the task allows an agent.
 * @property readablePaths defaults to the task directory. An empty list means nothing is readable.
 * @property steps defaults to one step per operation.
 */
data class PlanOptions(
    val baseBranch: String? = null,
    val operations: Set<ToolOperation>? = null,
    val readablePaths: List<String>? = null,
    val steps: List<PlanStep>? = null,
    val limits: PlanLimits = PlanLimits(),
    val lifetimeSeconds: Long = PlanLimits.MAX_LIFETIME_SECONDS,
    val channel: PlanChannel = PlanChannel.LOCAL,
)

/**
 * Standard 1 – Stage 1: the Session Plan record of v2 §8.5 (`RTB-D19`) and its digest.
 * Standard 1 – Stage 2: an immutable value, separate from `TaskContract`, that refers to the
 *                       task by ID and revision.
 * Standard 1 – Stage 3: collections are copied and unmodifiable, so a plan cannot change
 *                       after its [digest] is computed.
 * Standard 2 – Stage 4: immutable once constructed, so it may be shared between coroutines.
 *
 * Only [SessionPlanBuilder] creates plans, after every rule has passed. A plan grants nothing
 * until it is approved.
 */
class SessionPlan internal constructor(
    val taskId: String,
    val taskRevision: Int,
    val repository: String,
    val baseBranch: String,
    /** The task ID reduced to the form used in [taskBranch] and [taskDirectory]. */
    val slug: String,
    operations: Set<ToolOperation>,
    readablePaths: List<String>,
    steps: List<PlanStep>,
    val limits: PlanLimits,
    val lifetimeSeconds: Long,
    val channel: PlanChannel,
) {
    val taskBranch: String = "agent/$slug"

    /** Canonical (RTB-49) form, without a trailing `/`. It is the only write scope. */
    val taskDirectory: String = "tasks/$slug"

    val operations: Set<ToolOperation> =
        Collections.unmodifiableSet(LinkedHashSet(operations.sortedBy { it.wireName }))

    val readablePaths: List<String> =
        Collections.unmodifiableList(readablePaths.distinct().sorted())

    val steps: List<PlanStep> = Collections.unmodifiableList(ArrayList(steps))

    /** Lowercase hex SHA-256 of the canonical serialization. Approval is bound to this. */
    val digest: String = MessageDigest.getInstance("SHA-256")
        .digest(canonicalForm().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    /**
     * Version 1 canonical serialization: a fixed field order, each value prefixed with its
     * UTF-8 byte length and each list with its size, so that no two plans share a form.
     */
    private fun canonicalForm(): String = buildString {
        fun field(name: String, value: String) {
            append(name).append('=').append(value.toByteArray(Charsets.UTF_8).size)
            append(':').append(value).append('\n')
        }
        fun list(name: String, values: List<String>) {
            field("$name.size", values.size.toString())
            values.forEach { field(name, it) }
        }
        field("format", "gitana.session-plan.v1")
        field("taskId", taskId)
        field("taskRevision", taskRevision.toString())
        field("repository", repository)
        field("baseBranch", baseBranch)
        field("taskBranch", taskBranch)
        field("taskDirectory", taskDirectory)
        list("operation", this@SessionPlan.operations.map { it.wireName })
        list("readablePath", this@SessionPlan.readablePaths)
        list("step", this@SessionPlan.steps.map { it.operation.wireName })
        field("maxMutations", limits.maxMutations.toString())
        field("maxCommands", limits.maxCommands.toString())
        field("maxDraftBytes", limits.maxDraftBytes.toString())
        field("lifetimeSeconds", lifetimeSeconds.toString())
        field("channel", channel.wireName)
    }

    /** The options that rebuild this plan, used to check it again before it is used. */
    internal fun toOptions(): PlanOptions = PlanOptions(
        baseBranch = baseBranch,
        operations = operations,
        readablePaths = readablePaths,
        steps = steps,
        limits = limits,
        lifetimeSeconds = lifetimeSeconds,
        channel = channel,
    )

    override fun equals(other: Any?): Boolean = this === other || (other is SessionPlan && digest == other.digest)

    override fun hashCode(): Int = digest.hashCode()

    override fun toString(): String =
        "SessionPlan(taskId=$taskId, taskRevision=$taskRevision, digest=$digest)"
}
