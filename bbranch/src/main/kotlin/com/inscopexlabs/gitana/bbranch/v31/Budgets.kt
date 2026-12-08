package com.inscopexlabs.gitana.bbranch.v31

import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject

/**
 * The budgets of a dossier.
 *
 * Every budget is a positive integer with a named unit (section 3.3 of the addendum). The
 * byte budgets count raw octets of the stored files; the entry budget counts the entries of
 * the manifest; the token budget counts the tokens of the rendered handoff under the pinned
 * deterministic counter of [tokenCount].
 *
 * The values in [DEFAULT] are the defaults that V31-OI-06 proposed and that the Phase 0
 * specification recorded; they satisfy every cross field inequality of section 5.2 of the
 * Phase 0 specification.
 */
data class Budgets(
    val dossierBytesTotal: Int,
    val specBytes: Int,
    val instructionsBytes: Int,
    val policyBytes: Int,
    val invariantsBytes: Int,
    val contextBytesTotal: Int,
    val contextEntryBytesMax: Int,
    val contextEntriesMax: Int,
    val handoffTokens: Int,
    val handoffBytesMax: Int,
    val reportBytesMax: Int,
    val deliverablesBytes: Int,
) {

    /** The canonical form of the budgets. Every budget is required, none is ever absent. */
    fun toJson(): JsonValue.Obj = jsonObject(
        "dossier_bytes_total" to JsonValue.Num(dossierBytesTotal.toString()),
        "spec_bytes" to JsonValue.Num(specBytes.toString()),
        "instructions_bytes" to JsonValue.Num(instructionsBytes.toString()),
        "policy_bytes" to JsonValue.Num(policyBytes.toString()),
        "invariants_bytes" to JsonValue.Num(invariantsBytes.toString()),
        "context_bytes_total" to JsonValue.Num(contextBytesTotal.toString()),
        "context_entry_bytes_max" to JsonValue.Num(contextEntryBytesMax.toString()),
        "context_entries_max" to JsonValue.Num(contextEntriesMax.toString()),
        "handoff_tokens" to JsonValue.Num(handoffTokens.toString()),
        "handoff_bytes_max" to JsonValue.Num(handoffBytesMax.toString()),
        "report_bytes_max" to JsonValue.Num(reportBytesMax.toString()),
        "deliverables_bytes" to JsonValue.Num(deliverablesBytes.toString()),
    )

    companion object {
        /**
         * The defaults of V31-OI-06.
         *
         * The set is closed under the inequalities of the Phase 0 specification: every
         * category ceiling is at most the dossier ceiling, the context entry ceiling is at
         * most the context ceiling, and the handoff token budget equals the token count of
         * the handoff byte budget under [tokenCount].
         */
        val DEFAULT: Budgets = Budgets(
            dossierBytesTotal = 2097152,
            specBytes = 262144,
            instructionsBytes = 65536,
            policyBytes = 32768,
            invariantsBytes = 131072,
            contextBytesTotal = 1048576,
            contextEntryBytesMax = 262144,
            contextEntriesMax = 25,
            handoffTokens = 32768,
            handoffBytesMax = 131072,
            reportBytesMax = 65536,
            deliverablesBytes = 2097152,
        )
    }
}

/**
 * The pinned deterministic token counter of the handoff budget.
 *
 * The counter is ceil(utf8_bytes / 4) over the canonical rendered handoff. It is an
 * offline counter: it needs no tokenizer, no model and no network, so two installations
 * count the same handoff in the same way.
 */
fun tokenCount(utf8Bytes: Int): Int = (utf8Bytes + 3) / 4
