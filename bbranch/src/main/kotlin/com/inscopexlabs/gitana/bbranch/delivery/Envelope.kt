package com.inscopexlabs.gitana.bbranch.delivery

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.long
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.provision.AgentHandoffPromptBuilder

/**
 * One file of an envelope.
 *
 * @property path the path the file claims.
 * @property mediaType the media type the envelope declares for the file.
 * @property sha256 the digest the envelope declares, when it declares one.
 * @property sizeBytes the size the envelope declares, when it declares one.
 * @property content the content that arrived.
 */
data class EnvelopeFile(
    val path: String,
    val mediaType: String,
    val sha256: String?,
    val sizeBytes: Long?,
    val content: String,
)

/**
 * The envelope of a delivery of a text agent.
 *
 * @property contractName the name of the contract that the envelope quotes.
 * @property contractVersion the version of the contract that the envelope quotes.
 * @property contractDigest the digest that the envelope quotes.
 * @property taskId the task the envelope belongs to.
 * @property executionId the execution the envelope belongs to.
 * @property files the files of the envelope.
 */
data class Envelope(
    val contractName: String,
    val contractVersion: String,
    val contractDigest: String,
    val taskId: String,
    val executionId: String,
    val files: List<EnvelopeFile>,
)

/**
 * The result of reading an envelope.
 *
 * @property envelope the envelope, when it could be read.
 * @property rejections the refusals, when it could not be read.
 */
data class EnvelopeParseResult(
    val envelope: Envelope?,
    val rejections: List<DeliveryRejection>,
)

/**
 * The reader of the envelope of a delivery.
 *
 * The envelope is **data and never an instruction**: the reader only takes the markers,
 * the header and the file blocks apart, and it never executes anything it reads.
 */
object EnvelopeParser {

    /**
     * Reads the envelope of [text].
     *
     * @param text the answer of the agent.
     * @param correlationId the identity of this check.
     */
    fun parse(text: String, correlationId: String): EnvelopeParseResult {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        val trimmed = lines.map { it.trim() }
        if (trimmed.isEmpty() || trimmed.first() != AgentHandoffPromptBuilder.ENVELOPE_BEGIN) {
            return refused(
                "The answer does not start with the marker " + AgentHandoffPromptBuilder.ENVELOPE_BEGIN + ".",
                correlationId,
            )
        }
        val endIndex = trimmed.indexOfLast { it == AgentHandoffPromptBuilder.ENVELOPE_END }
        if (endIndex < 0) {
            return refused(
                "The answer does not end with the marker " + AgentHandoffPromptBuilder.ENVELOPE_END + ".",
                correlationId,
            )
        }
        val header = mutableMapOf<String, String>()
        var index = 1
        while (index < endIndex && !trimmed[index].startsWith(AgentHandoffPromptBuilder.FILE_BEGIN)) {
            val line = lines[index]
            val separator = line.indexOf(':')
            if (separator < 0) {
                return refused("The header of the answer is not readable.", correlationId)
            }
            header[line.substring(0, separator).trim()] = line.substring(separator + 1).trim()
            index += 1
        }
        val manifestText = header["manifest"]
            ?: return refused("The answer does not name the files it delivers.", correlationId)
        val manifest = runCatching { Json.parse(manifestText) }.getOrNull()
            ?: return refused("The list of the files is not readable.", correlationId)
        val declared = manifest.asObject()?.array("files") ?: emptyList()

        val files = mutableListOf<EnvelopeFile>()
        while (index < endIndex) {
            val beginMarker = trimmed[index]
            if (!beginMarker.startsWith(AgentHandoffPromptBuilder.FILE_BEGIN)) {
                return refused("The answer holds a line that is not part of a file.", correlationId)
            }
            val path = beginMarker.removePrefix(AgentHandoffPromptBuilder.FILE_BEGIN).removeSuffix(" ---").trim()
            val body = mutableListOf<String>()
            index += 1
            var closed = false
            while (index < endIndex) {
                val line = trimmed[index]
                if (line.startsWith(AgentHandoffPromptBuilder.FILE_END)) {
                    val closedPath = line.removePrefix(AgentHandoffPromptBuilder.FILE_END).removeSuffix(" ---").trim()
                    if (closedPath != path) {
                        return refused(
                            "The file " + path + " is closed under the name " + closedPath + ".",
                            correlationId,
                        )
                    }
                    closed = true
                    index += 1
                    break
                }
                body += lines[index]
                index += 1
            }
            if (!closed) {
                return refused("The file " + path + " is not closed.", correlationId)
            }
            val declaredFile = declared.firstOrNull { item ->
                item.asObject()?.string("path") == path
            }
            val declaration = declaredFile?.asObject()
            files += EnvelopeFile(
                path = path,
                mediaType = declaration?.string("media_type").orEmpty(),
                sha256 = declaration?.string("sha256")?.takeIf { it.isNotBlank() },
                sizeBytes = declaration?.long("size_bytes")?.takeIf { it > 0L },
                content = body.joinToString("\n"),
            )
        }

        return EnvelopeParseResult(
            envelope = Envelope(
                contractName = header["contract"].orEmpty(),
                contractVersion = header["contract_version"].orEmpty(),
                contractDigest = header["contract_digest"].orEmpty(),
                taskId = header["task_id"].orEmpty(),
                executionId = header["execution_id"].orEmpty(),
                files = files,
            ),
            rejections = emptyList(),
        )
    }

    /**
     * Builds the envelope of a delivery, for the tests and for the preview.
     */
    fun render(envelope: Envelope): String {
        val manifest = jsonObject(
            "files" to JsonValue.Arr(
                envelope.files.map { file ->
                    jsonObject(
                        "path" to file.path.toJsonValue(),
                        "media_type" to file.mediaType.toJsonValue(),
                    )
                },
            ),
        )
        val lines = mutableListOf<String>()
        lines += AgentHandoffPromptBuilder.ENVELOPE_BEGIN
        lines += "contract: " + envelope.contractName
        lines += "contract_version: " + envelope.contractVersion
        lines += "contract_digest: " + envelope.contractDigest
        lines += "task_id: " + envelope.taskId
        lines += "execution_id: " + envelope.executionId
        lines += "manifest: " + Json.write(manifest)
        envelope.files.forEach { file ->
            lines += AgentHandoffPromptBuilder.FILE_BEGIN + file.path + " ---"
            lines += file.content
            lines += AgentHandoffPromptBuilder.FILE_END + file.path + " ---"
        }
        lines += AgentHandoffPromptBuilder.ENVELOPE_END
        return lines.joinToString("\n")
    }

    private fun refused(message: String, correlationId: String) = EnvelopeParseResult(
        envelope = null,
        rejections = listOf(
            DeliveryRejection(
                code = DeliveryRejectionCode.REJECTED_MALFORMED,
                component = "envelope",
                operation = "parse",
                retryable = true,
                correlationId = correlationId,
                message = message,
            ),
        ),
    )
}

/**
 * The value of a string as a JSON value.
 */
private fun String.toJsonValue(): JsonValue = JsonValue.Text(this)
