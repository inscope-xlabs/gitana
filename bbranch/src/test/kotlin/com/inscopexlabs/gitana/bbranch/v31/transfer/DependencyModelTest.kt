package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tests of the model of the dependencies.
 */
class DependencyModelTest {

    private fun contract(requires: String, blocks: String = ""): Btc12Contract {
        val block = if (blocks.isBlank()) "" else "\n              blocks: [$blocks]"
        return Btc12Contract.parse(
            """
            task:
              task_id: "task-a"
            dependencies:
              requires: [$requires]$block
            """.trimIndent() + "\n",
        )
    }

    @Test
    fun `the graph keeps the required tasks`() {
        val graph = DependencyGraph.of(listOf(contract("\"task-b\""))).getOrThrow()
        assertEquals(listOf("task-b"), graph.requiresOf("task-a"))
        assertEquals(listOf("task-b"), graph.transitiveRequires("task-a"))
    }

    @Test
    fun `the blocked tasks are refused because the POC keeps the required tasks only`() {
        val refused = DependencyGraph.of(listOf(contract("[]", "\"task-c\"")))
        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull()!!.message!!.contains("blocked tasks"))
    }

    @Test
    fun `a task that requires itself is refused`() {
        val refused = DependencyGraph.of(listOf(contract("\"task-a\"")))
        assertTrue(refused.isFailure)
    }

    @Test
    fun `a cycle is refused`() {
        val first = Btc12Contract.parse(
            """
            task:
              task_id: "task-a"
            dependencies:
              requires: ["task-b"]
            """.trimIndent() + "\n",
        )
        val second = Btc12Contract.parse(
            """
            task:
              task_id: "task-b"
            dependencies:
              requires: ["task-a"]
            """.trimIndent() + "\n",
        )
        val refused = DependencyGraph.of(listOf(first, second))
        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull()!!.message!!.contains("cycle"))
    }

    @Test
    fun `a dependency that is not in a terminal state is refused`() {
        val graph = DependencyGraph(mapOf("task-a" to listOf("task-b")))
        val refusals = DependencyGate.refusals(
            graph,
            "task-a",
            DependencySnapshot.of("task-b" to DependencyState.IN_PROGRESS),
        )
        assertEquals(1, refusals.size)
        assertTrue(refusals.first().contains("not in a terminal state"))
    }

    @Test
    fun `a dependency that failed is refused`() {
        val graph = DependencyGraph(mapOf("task-a" to listOf("task-b")))
        val refusals = DependencyGate.refusals(
            graph,
            "task-a",
            DependencySnapshot.of("task-b" to DependencyState.FAILED),
        )
        assertEquals(1, refusals.size)
        assertTrue(refusals.first().contains("not an allowed terminal state"))
    }

    @Test
    fun `a dependency whose output is not available is refused`() {
        val graph = DependencyGraph(mapOf("task-a" to listOf("task-b")))
        val refusals = DependencyGate.refusals(
            graph,
            "task-a",
            DependencySnapshot(
                states = mapOf("task-b" to DependencyState.COMPLETE),
                outputs = emptyMap(),
            ),
        )
        assertEquals(1, refusals.size)
        assertTrue(refusals.first().contains("not available"))
    }

    @Test
    fun `a dependency that is complete and whose output is there is allowed`() {
        val graph = DependencyGraph(mapOf("task-a" to listOf("task-b")))
        val refusals = DependencyGate.refusals(
            graph,
            "task-a",
            DependencySnapshot(
                states = mapOf("task-b" to DependencyState.COMPLETE),
                outputs = mapOf(
                    "task-b" to DependencyOutput("task-b", "abc123", "rec-transfer-1"),
                ),
            ),
        )
        assertEquals(emptyList<String>(), refusals)
    }
}
