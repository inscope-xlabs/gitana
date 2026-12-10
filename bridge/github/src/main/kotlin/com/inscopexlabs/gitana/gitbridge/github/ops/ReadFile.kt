// bridge/github/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/github/ops/ReadFile.kt
package com.inscopexlabs.gitana.gitbridge.github.ops

import com.inscopexlabs.gitana.gitbridge.contracts.tool.ReadFileArgs
import com.inscopexlabs.gitana.gitbridge.contracts.tool.ToolResult
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubFailure
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubJson
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubMethod
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubRequest
import com.inscopexlabs.gitana.gitbridge.github.client.GitHubTransport
import com.inscopexlabs.gitana.gitbridge.github.client.UpstreamErrorMapper
import com.inscopexlabs.gitana.gitbridge.github.client.encodePathSegments
import com.inscopexlabs.gitana.gitbridge.core.limits.DefaultResourceLimits
import com.inscopexlabs.gitana.gitbridge.core.limits.utf8ByteLengthExceeds
import com.inscopexlabs.gitana.gitbridge.github.codec.Base64Content

/**
 * Standard 1 – Stage 1: A file is read through
 *                       `GET /repos/{owner}/{repo}/contents/{path}`.
 * Standard 1 – Stage 2: The transport is injected; the operation keeps no
 *                       state between calls.
 * Standard 1 – Stage 3: A missing file, a directory, a binary payload and an
 *                       oversized payload each produce their documented
 *                       outcome, and a non-successful response is mapped to a
 *                       typed error.
 * Standard 2 – Stage 4: Requests run sequentially in the caller's scope,
 *                       so cancellation stops the remaining requests.
 * Standard 2 – Stage 5: The transport is injected; success, 409 and 429
 *                       are covered by mocked-REST contract tests.
 *
 * Spec 7, 7.1, RTB-T19, `DV-RTB-RESPONSE-MAX-BYTES`.
 */
internal class ReadFile private constructor(
    private val transport: GitHubTransport,
    private val maxContentBytesProvider: () -> Int,
) {
    internal constructor(
        transport: GitHubTransport,
        maxContentBytes: Int = DEFAULT_MAX_CONTENT_BYTES,
    ) : this(transport = transport, maxContentBytesProvider = { maxContentBytes })

    internal constructor(
        transport: GitHubTransport,
        maxContentBytesProvider: () -> Int,
        @Suppress("UNUSED_PARAMETER") dynamic: Unit = Unit,
    ) : this(transport = transport, maxContentBytesProvider = maxContentBytesProvider)

    /** Reads `args.path` at `args.ref` from `owner/name`. */
    suspend fun run(owner: String, name: String, args: ReadFileArgs): ToolResult.FileContent {
        val response = transport.send(
            GitHubRequest(
                method = GitHubMethod.GET,
                path = "/repos/$owner/$name/contents/${encodePathSegments(args.path)}",
                query = mapOf("ref" to args.ref),
            ),
        )
        if (!response.isSuccessful) throw UpstreamErrorMapper.failure(response)

        // GitHub answers a directory with an array of its entries.
        if (GitHubJson.parseArray(response.body) != null) {
            throw GitHubFailure.unsupportedContent("The requested path is a directory, not a file")
        }

        val json = GitHubJson.parseObject(response.body)
            ?: throw GitHubFailure.malformed("contents")

        // A directory or a submodule is not readable text content.
        val type = GitHubJson.string(json, "type")
        if (type != null && type != "file") {
            throw GitHubFailure.unsupportedContent(
                "The requested path is a '$type', not a readable file",
            )
        }

        val sha = GitHubJson.string(json, "sha")
            ?: throw GitHubFailure.malformed("contents")

        val encoding = GitHubJson.string(json, "encoding")
        val raw = GitHubJson.string(json, "content")
        if (encoding == null || encoding == "none" || raw == null) {
            // GitHub omits the payload for files it cannot inline.
            throw GitHubFailure.payloadTooLarge(
                "GitHub did not return the file content; the file is too large to inline",
            )
        }
        if (encoding != "base64") {
            throw GitHubFailure.unsupportedContent(
                "GitHub returned the file content in an unsupported encoding",
            )
        }

        val content = when (val decoded = Base64Content.decode(raw)) {
            is Base64Content.DecodeResult.Rejected ->
                throw GitHubFailure.unsupportedContent(decoded.reason)

            is Base64Content.DecodeResult.Decoded -> decoded.content
        }

        val maxContentBytes = maxContentBytesProvider()
        if (utf8ByteLengthExceeds(content, maxContentBytes.toLong())) {
            throw GitHubFailure.payloadTooLarge(
                "The file content exceeds the $maxContentBytes byte ceiling",
            )
        }

        return ToolResult.FileContent(
            path = args.path,
            ref = args.ref,
            sha = sha,
            content = content,
        )
    }

    private companion object {
        /** Maximum size of decoded file content (`DV-RTB-RESPONSE-MAX-BYTES`). */
        const val DEFAULT_MAX_CONTENT_BYTES: Int = DefaultResourceLimits.DEFAULT_MAX_RESPONSE_BYTES.toInt()
    }
}
