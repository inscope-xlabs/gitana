/**
 * E6 — Every emitted command template/parameter matches the actual parser.
 *
 * Plan reference: §11 "Deficiencies" bullet 7: "Every emitted command
 * template/parameter must match the actual parser."
 *
 * The threat: NavigationPanelBuilder emits command templates that the agent
 * is expected to invoke. If a template does not match the parser (wrong
 * parameter name, missing required field, wrong percent-encoding), the agent
 * follows the panel and the parser refuses — leaving the agent stuck.
 *
 * Approach: for every command template the panel can emit, parse it through
 * the actual command parser and assert acceptance. If the parser lives in
 * `DraftCommandService` (E7), this is a cross-module conformance test.
 *
 * Depends on D-E6-8 (template source and parser location).
 */
package com.inscope.gitana.bridge.core.session

import kotlin.test.Test
import kotlin.test.Ignore
import kotlin.test.fail

class NavigationPanelCommandTemplateConformanceTest {

    // TODO: enumerate all command templates from D-E6-8.
    private fun allEmittedTemplates(): List<CommandTemplate> =
        fail("TODO: allEmittedTemplates helper — see D-E6-8")

    private fun parseViaDraftService(_template: CommandTemplate, _params: Map<String, String>): ParseResult =
        fail("TODO: parseViaDraftService helper — cross-module if parser is in E7")

    // ---------------------------------------------------------------
    // Per-template conformance
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every emitted template parses cleanly with sample parameters`() {
        TODO("for each template: parse with a valid sample; assert acceptance")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every emitted template has all required parameters present in the parser`() {
        TODO("for each template: confirm the parser requires nothing the template omits")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every emitted template has no parameter the parser rejects as unknown`() {
        TODO("for each template: confirm no parameter triggers 'unknown param' refusal")
    }

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every emitted template encodes parameter values per parser contract`() {
        TODO("for each template: percent-encode per contract; assert parser accepts")
    }

    // ---------------------------------------------------------------
    // Parser evolves, template must follow
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold — depends on D-E6-8")
    fun `every parser operation has a corresponding emitted template`() {
        TODO("inverse check — every ToolOperation reachable from panel has a template")
    }

    // ---------------------------------------------------------------
    // Privacy
    // ---------------------------------------------------------------

    @Test @Ignore("E6: scaffold")
    fun `template rendering does not include challenge, credentials, or session ids`() {
        TODO("assert rendered templates are free of secrets")
    }
}