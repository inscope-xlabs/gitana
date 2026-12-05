package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * E6 — Every emitted command template/parameter matches the actual parser.
 */
class NavigationPanelCommandTemplateConformanceTest {

    private val allowedParserParams = setOf(
        "cmd",
        "seq",
        "op",
        "field",
        "value",
        "enc",
        "data",
        "part",
        "hash",
        "page",
    )

    private fun requiredParamsFor(command: String): Set<String> = when (command) {
        "status" -> setOf("cmd")
        "new" -> setOf("cmd", "op", "seq")
        "set" -> setOf("cmd", "field", "value", "seq")
        "append" -> setOf("cmd", "field", "enc", "data", "seq")
        "replace" -> setOf("cmd", "part", "enc", "data", "seq")
        "unset" -> setOf("cmd", "field", "seq")
        "preview" -> setOf("cmd", "seq")
        "show" -> setOf("cmd", "field", "page", "seq")
        "commit" -> setOf("cmd", "hash", "seq")
        "cancel" -> setOf("cmd", "seq")
        else -> error("Unknown command $command")
    }

    private fun dispatchTemplate(
        service: DraftCommandService,
        session: Session,
        rawParams: Map<String, String>,
    ): CommandResult {
        val decoded = rawParams.mapValues { (_, v) -> URLDecoder.decode(v, Charsets.UTF_8) }
        return service.handle(
            session = session,
            command = decoded.getValue("cmd"),
            seq = decoded["seq"]?.toIntOrNull(),
            op = decoded["op"],
            field = decoded["field"],
            value = decoded["value"],
            enc = decoded["enc"],
            data = decoded["data"],
            part = decoded["part"],
            hash = decoded["hash"],
            page = decoded["page"]?.toIntOrNull(),
        )
    }

    // ---------------------------------------------------------------
    // Per-template conformance
    // ---------------------------------------------------------------

    @Test
    fun `every emitted template parses cleanly with sample parameters`() {
        val harness = E6SessionHarness()
        val templates = harness.fakeCommandTemplateRegistry(nextSeq = 1)
        assertTrue(templates.isNotEmpty())

        val active = harness.fakeSessionRecord(
            state = SessionState.ACTIVE,
            challenge = null,
            operations = setOf(ToolOperation.WRITE_FILE, ToolOperation.READ_FILE),
        ).session

        // Execute realistic sequence through DraftCommandService using every distinct command template.
        val service = DraftCommandService(
            clock = harness.clock,
            agentContentEnabled = { true },
        )

        assertTrue(dispatchTemplate(service, active, mapOf("cmd" to "status")) is CommandResult.Accepted)
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "new", "op" to ToolOperation.WRITE_FILE.wireName, "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "set", "field" to "path", "value" to "tasks/task-s5/note.md", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "append", "field" to "content", "enc" to "text", "data" to "hello", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        val partId = (service.currentDraft(active.id)?.get("content") as DraftFieldValue.Parts).parts.first().id
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "replace", "part" to partId, "enc" to "text", "data" to "updated", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "show", "field" to "content", "page" to "1", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        val previewRes = dispatchTemplate(
            service,
            active,
            mapOf("cmd" to "preview", "seq" to service.nextSeq(active.id).toString()),
        ) as CommandResult.Accepted
        assertNotNull(previewRes.previewDigest)

        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "commit", "hash" to previewRes.previewDigest!!, "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )

        // Fresh draft to verify unset and cancel parse cleanly as well.
        service.clearUnresolved(active.id)
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "new", "op" to ToolOperation.WRITE_FILE.wireName, "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "set", "field" to "path", "value" to "tasks/task-s5/other.md", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "unset", "field" to "path", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "cancel", "seq" to service.nextSeq(active.id).toString()),
            ) is CommandResult.Accepted,
        )
    }

    @Test
    fun `every emitted template has all required parameters present in the parser`() {
        val harness = E6SessionHarness()
        val templates = harness.fakeCommandTemplateRegistry(nextSeq = 1)

        templates.forEach { template ->
            val required = requiredParamsFor(template.command)
            assertTrue(
                "Template ${template.rawQuery} on ${template.node} missed required params $required",
                template.paramKeys.containsAll(required),
            )
        }
    }

    @Test
    fun `every emitted template has no parameter the parser rejects as unknown`() {
        val harness = E6SessionHarness()
        val templates = harness.fakeCommandTemplateRegistry(nextSeq = 1)

        templates.forEach { template ->
            val unknown = template.paramKeys - allowedParserParams
            assertTrue(
                "Template ${template.rawQuery} on ${template.node} contained unknown params: $unknown",
                unknown.isEmpty(),
            )
        }
    }

    @Test
    fun `every emitted template encodes parameter values per parser contract`() {
        val harness = E6SessionHarness()
        val active = harness.fakeSessionRecord(
            state = SessionState.ACTIVE,
            challenge = null,
            operations = setOf(ToolOperation.WRITE_FILE),
        ).session
        val service = DraftCommandService(
            clock = harness.clock,
            agentContentEnabled = { true },
        )

        assertTrue(
            dispatchTemplate(
                service,
                active,
                mapOf("cmd" to "new", "op" to URLEncoder.encode(ToolOperation.WRITE_FILE.wireName, Charsets.UTF_8), "seq" to "1"),
            ) is CommandResult.Accepted,
        )
        val encodedPath = URLEncoder.encode("tasks/task-s5/hello world.md", Charsets.UTF_8)
        val setRes = dispatchTemplate(
            service,
            active,
            mapOf("cmd" to "set", "field" to "path", "value" to encodedPath, "seq" to "2"),
        )
        assertTrue(setRes is CommandResult.Accepted)
        val storedScalar = service.currentDraft(active.id)?.get("path") as DraftFieldValue.Scalar
        assertEquals("tasks/task-s5/hello world.md", storedScalar.value)
    }

    // ---------------------------------------------------------------
    // Parser evolves, template must follow
    // ---------------------------------------------------------------

    @Test
    fun `every parser operation has a corresponding emitted template`() {
        val harness = E6SessionHarness()
        val emittedCommands = harness.fakeCommandTemplateRegistry(nextSeq = 1).map { it.command }.toSet()
        val parserCommands = setOf(
            "new",
            "set",
            "append",
            "replace",
            "unset",
            "preview",
            "show",
            "commit",
            "cancel",
            "status",
        )

        assertEquals(parserCommands, emittedCommands)

        // Every ToolOperation present in a session's grant appears in the TASK block and works with `new`.
        val allOpsSession = harness.fakeSessionRecord(
            state = SessionState.ACTIVE,
            challenge = null,
            operations = ToolOperation.entries.toSet(),
        ).session
        val panel = (harness.panelBuilder.build(allOpsSession, node = SurfaceNode.HUB) as PanelBuildResult.Built).panel
        ToolOperation.entries.forEach { op ->
            assertTrue("TASK block missing operation ${op.wireName}", panel.contains(op.wireName))
        }
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test
    fun `template rendering does not include challenge, credentials, or session ids`() {
        val harness = E6SessionHarness()
        val session = harness.fakeSessionRecord(
            sessionId = "ses_secret_template_check",
            state = SessionState.ACTIVE,
            challenge = null,
        ).session

        listOf(
            SurfaceNode.HUB,
            SurfaceNode.DRAFT,
            SurfaceNode.PREVIEW,
            SurfaceNode.APPROVAL,
            SurfaceNode.RESULT,
            SurfaceNode.WAIT,
        ).forEach { node ->
            val built = harness.panelBuilder.build(session, node = node) as PanelBuildResult.Built
            assertFalse("Session ID leaked into rendered panel", built.panel.contains("ses_secret_template_check"))
            assertFalse("Live capability leaked instead of placeholder", built.panel.contains("cap_"))
            assertTrue(built.panel.contains("t=<capability>"))
        }
    }
}
