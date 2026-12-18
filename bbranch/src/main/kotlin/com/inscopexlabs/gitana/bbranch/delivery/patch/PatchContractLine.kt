package com.inscopexlabs.gitana.bbranch.delivery.patch

/**
 * The `Contract: <digest>` line that ties a patch to the contract revision it was prepared for.
 * A unified diff otherwise says nothing about its task, so an out-of-date patch could be applied.
 */
object PatchContractLine {

    /** Present in a handoff that asks for the line. Older handoffs lack it, so their tasks do not require it. */
    const val HANDOFF_HEADING: String = "## Required first line of the patch"

    private val LINE = Regex("^Contract:[ \\t]*`?([0-9a-fA-F]{64})`?[ \\t]*$")

    fun of(digest: String): String = "Contract: " + digest

    /**
     * Splits [patchText] into the digest named above the first file section, if any, and the diff without that line.
     */
    fun extract(patchText: String): Pair<String?, String> {
        val lines = patchText.split("\n")
        for ((index, raw) in lines.withIndex()) {
            val line = raw.removeSuffix("\r")
            if (line.startsWith("--- ") || line.startsWith("diff ")) break
            val digest = LINE.find(line)?.groupValues?.get(1) ?: continue
            var rest = lines.drop(index + 1)
            while (rest.isNotEmpty() && rest.first().isBlank()) rest = rest.drop(1)
            return digest.lowercase() to (lines.take(index) + rest).joinToString("\n")
        }
        return null to patchText
    }
}
