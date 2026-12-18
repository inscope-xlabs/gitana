package com.inscopexlabs.gitana.bbranch.ledger

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Plain-text forms of ledger entries, for the clipboard and for export.
 *
 * Times are written in UTC so that a copied entry means the same on every device.
 */
object LedgerFormat {

    /** One entry as a block of text: a header line, then the detail and the hash when there are any. */
    fun entry(entry: AuditEntry): String = buildString {
        append('#').append(entry.sequence)
        append(' ').append(timestamp(entry.recordedAtMillis))
        append(" [").append(entry.category.wireName).append(']')
        append(' ').append(entry.event)
        append(" (").append(entry.actor).append(')')
        append('\n').append(entry.summary)
        entry.detail?.takeIf { it.isNotBlank() }?.let { append('\n').append(it) }
        entry.hash?.let { append("\nhash: ").append(it) }
    }

    /** Several entries, in the order given, separated by a blank line. */
    fun entries(entries: List<AuditEntry>): String = entries.joinToString("\n\n") { entry(it) }

    /** A whole ledger as an export document, with a header that names the task and the check result. */
    fun export(taskId: String, entries: List<AuditEntry>, verification: LedgerVerification): String =
        buildString {
            append("Build Branch audit ledger\n")
            append("task: ").append(taskId).append('\n')
            append("entries: ").append(entries.size).append('\n')
            append("chain: ")
            append(
                if (verification.intact) {
                    "intact (${verification.checked} chained, ${verification.unchained} earlier unchained)"
                } else {
                    "BROKEN at #${verification.brokenAtSequence}"
                },
            )
            append("\n\n")
            append(entries(entries))
            append('\n')
        }

    /** The time as `yyyy-MM-dd HH:mm:ss'Z'` in UTC. */
    fun timestamp(millis: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(millis))
    }
}
