package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract

/**
 * The state of a task that another task requires.
 *
 * The states are the ones of section 6.4 of the addendum. A dependency may only be used
 * when it is complete: a failed, an aborted, a rejected or a superseded dependency is
 * terminal, but it is not an allowed terminal state, and a dependency that is still
 * running is not terminal at all.
 */
enum class DependencyState {

    /** The dependency is not known. */
    MISSING,

    /** The dependency is still running. */
    IN_PROGRESS,

    /** The dependency is complete and its output was accepted. */
    COMPLETE,

    /** The dependency failed. */
    FAILED,

    /** The dependency was aborted. */
    ABORTED,

    /** The dependency was rejected. */
    REJECTED,

    /** The dependency was superseded by another one. */
    SUPERSEDED;

    /** Whether the state is terminal. */
    val terminal: Boolean get() = this != MISSING && this != IN_PROGRESS

    companion object {

        /** The terminal states in which a dependency may be used. */
        val ALLOWED: Set<DependencyState> = setOf(COMPLETE)
    }
}

/**
 * The accepted output of a dependency.
 *
 * The output identity is what makes the dependency usable: a dependency that is complete
 * but whose output is not named cannot be checked, and a dependency whose output cannot
 * be named is not available.
 *
 * @property taskId the task that produced the output.
 * @property acceptedSha the commit that carries the accepted work.
 * @property transferRecordId the trusted record of the transfer that accepted it.
 */
data class DependencyOutput(
    val taskId: String,
    val acceptedSha: String,
    val transferRecordId: String,
)

/**
 * The state and the output of every task that a task requires.
 *
 * @property states the state of every known dependency.
 * @property outputs the accepted output of every dependency that has one.
 */
data class DependencySnapshot(
    val states: Map<String, DependencyState>,
    val outputs: Map<String, DependencyOutput>,
) {

    companion object {

        /** Builds a snapshot from the states of the dependencies. */
        fun of(vararg entries: Pair<String, DependencyState>): DependencySnapshot =
            DependencySnapshot(entries.toMap(), emptyMap())
    }
}

/**
 * The graph of the dependencies of the tasks.
 *
 * The graph holds the required tasks only. The blocked tasks are not a mechanism of the
 * POC: the decision of V31-OI-11 keeps the required tasks and drops the blocked ones,
 * and a contract that declares them is refused rather than half honoured.
 *
 * @property edges the required tasks of every task.
 */
class DependencyGraph(val edges: Map<String, List<String>>) {

    /** The tasks that the task requires. */
    fun requiresOf(taskId: String): List<String> = edges[taskId] ?: emptyList()

    /** The tasks that the task requires, directly or through another task. */
    fun transitiveRequires(taskId: String): List<String> {
        val found = linkedSetOf<String>()
        val pending = ArrayDeque(requiresOf(taskId))
        while (pending.isNotEmpty()) {
            val next = pending.removeFirst()
            if (!found.add(next)) {
                continue
            }
            requiresOf(next).forEach { dependency -> pending.addLast(dependency) }
        }
        return found.toList()
    }

    /** The cycles of the graph; an empty list means that the graph is acyclic. */
    fun cycles(): List<List<String>> {
        val found = mutableListOf<List<String>>()
        val visited = mutableMapOf<String, Int>()
        val stack = mutableListOf<String>()

        fun visit(node: String) {
            visited[node] = 1
            stack += node
            for (next in edges[node] ?: emptyList()) {
                when (visited[next] ?: 0) {
                    0 -> visit(next)
                    1 -> {
                        val start = stack.indexOf(next)
                        if (start >= 0) {
                            found += stack.subList(start, stack.size).toList()
                        }
                    }
                }
            }
            stack.removeAt(stack.size - 1)
            visited[node] = 2
        }

        for (node in edges.keys) {
            if ((visited[node] ?: 0) == 0) {
                visit(node)
            }
        }
        return found
    }

    companion object {

        /**
         * Builds the graph of the contracts of the tasks.
         *
         * The build fails closed: a contract that declares blocked tasks, a contract that
         * requires itself and a graph that holds a cycle are all refused, because a graph
         * that cannot be read cannot be trusted to order the work.
         *
         * @param contracts the contracts of the tasks of the graph.
         * @return the graph, or the reason why it was refused.
         */
        fun of(contracts: List<Btc12Contract>): Result<DependencyGraph> {
            val edges = linkedMapOf<String, List<String>>()
            for (contract in contracts) {
                val taskId = contract.taskId
                    ?: return Result.failure(
                        IllegalArgumentException("A contract without a task id cannot be a node of the graph."),
                    )
                if (contract.blocks.isNotEmpty()) {
                    return Result.failure(
                        IllegalArgumentException(
                            "The contract of " + taskId + " declares blocked tasks. The POC keeps the required " +
                                "tasks only, so the blocked tasks are not a supported mechanism.",
                        ),
                    )
                }
                if (contract.requires.contains(taskId)) {
                    return Result.failure(IllegalArgumentException("The task " + taskId + " requires itself."))
                }
                edges[taskId] = contract.requires
            }
            val graph = DependencyGraph(edges)
            val cycles = graph.cycles()
            if (cycles.isNotEmpty()) {
                return Result.failure(
                    IllegalArgumentException(
                        "The dependencies form a cycle at " + cycles.first().joinToString(" -> ") + ".",
                    ),
                )
            }
            return Result.success(graph)
        }
    }
}

/**
 * The gate of the dependencies of a task.
 *
 * The gate is the check T2 of the transfer gate of section 6.2 of the addendum. It asks
 * the same three questions in the same order for every dependency: is the dependency in
 * an allowed terminal state, is its output named, and does that output belong to the
 * dependency itself.
 */
object DependencyGate {

    /**
     * The reasons why the dependencies of a task are not usable.
     *
     * @param graph the graph of the dependencies.
     * @param taskId the task whose dependencies are checked.
     * @param snapshot the state and the output of the dependencies.
     * @return the reasons; an empty list means that the dependencies may be used.
     */
    fun refusals(graph: DependencyGraph, taskId: String, snapshot: DependencySnapshot): List<String> {
        val refusals = mutableListOf<String>()
        val cycles = graph.cycles()
        if (cycles.isNotEmpty()) {
            refusals += "The dependencies form a cycle at " + cycles.first().joinToString(" -> ") + "."
            return refusals
        }
        for (dependency in graph.transitiveRequires(taskId)) {
            val state = snapshot.states[dependency] ?: DependencyState.MISSING
            if (!state.terminal) {
                refusals += "The dependency " + dependency + " is not in a terminal state."
                continue
            }
            if (state !in DependencyState.ALLOWED) {
                refusals += "The dependency " + dependency + " ended in the state " + state.name.lowercase() +
                    ", which is not an allowed terminal state."
                continue
            }
            val output = snapshot.outputs[dependency]
            if (output == null || output.acceptedSha.isBlank()) {
                refusals += "The accepted output of the dependency " + dependency + " is not available."
                continue
            }
            if (output.taskId != dependency) {
                refusals += "The accepted output of the dependency " + dependency + " names another task."
            }
        }
        return refusals
    }
}
