package com.inscopexlabs.gitana.bbranch.ui.task

import com.inscopexlabs.gitana.bbranch.delivery.DeliveryOutcome
import com.inscopexlabs.gitana.bbranch.delivery.patch.AdmittedPatchSet
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchRejection

/**
 * Formats operator-facing clipboard validation reports for structured-text and patch deliveries.
 */
internal object TaskReportFormatter {

    fun formatDeliveryValidationReport(outcome: DeliveryOutcome): String {
        val lines = mutableListOf<String>()
        lines += if (outcome.accepted) {
            "Delivery validation: ACCEPTED"
        } else {
            "Delivery validation: REFUSED"
        }
        lines += "totalBytes=${outcome.totalBytes}"
        outcome.files.forEach { file ->
            val linePart = file.line?.let { " (line $it)" } ?: ""
            lines += "${file.state.name} — ${file.path}$linePart"
            lines += "  ${file.message}"
        }
        outcome.rejections.forEach { rejection ->
            lines += rejection.message
            lines += "  ${rejection.code.name} / ${rejection.component} / ${rejection.operation} / ${rejection.correlationId}"
        }
        return lines.joinToString("\n")
    }

    fun formatPatchValidationReport(
        rejections: List<PatchRejection>,
        admitted: AdmittedPatchSet?,
    ): String {
        val lines = mutableListOf<String>()
        if (rejections.isNotEmpty()) {
            lines += "Patch validation: REJECTED"
            rejections.forEach { rejection ->
                lines += rejection.message
                val detail = listOfNotNull(
                    rejection.code.name,
                    rejection.path,
                    rejection.hunkIndex?.let { "hunk $it" },
                    rejection.line?.let { "line $it" },
                ).joinToString(" · ")
                if (detail.isNotBlank()) {
                    lines += "  $detail"
                }
            }
        }
        admitted?.let { set ->
            lines += "Patch validation: ADMITTED"
            val preview = set.preview
            lines += "+${preview.totalAddedFiles} added, ~${preview.totalModifiedFiles} modified, -${preview.totalDeletedFiles} deleted · ${preview.totalResultBytes} bytes"
            lines += "stagedTreeDigest=${preview.stagedTreeDigest}"
            preview.files.forEach { file ->
                lines += "${file.changeKind.name} — ${file.path}"
                lines += "  old=${file.oldBytes ?: 0}B -> new=${file.newBytes ?: 0}B (${file.hunkCount} hunk, +${file.additions}/-${file.deletions}) · ${file.validationState}"
            }
        }
        return lines.joinToString("\n")
    }
}
