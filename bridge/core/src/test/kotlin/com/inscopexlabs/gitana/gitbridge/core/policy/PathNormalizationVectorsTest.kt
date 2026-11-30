// bridge/core/src/test/kotlin/com/inscopexlabs/gitana/gitbridge/core/policy/PathNormalizationVectorsTest.kt
package com.inscopexlabs.gitana.gitbridge.core.policy

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Parameterized conformance suite executing every vector in
 * `schemas/path-normalization-test-vectors.v1.json` (RTB-49, RTB-T10).
 */
@RunWith(Parameterized::class)
class PathNormalizationVectorsTest(
    private val id: String,
    private val inputKind: String,
    private val input: String,
    private val expected: String,
    private val canonical: String?,
    private val repoRoot: String?,
    private val symlinkTarget: String?,
) {

    private val normalizer = PathNormalizer()

    @Test
    fun `vector matches RTB-49 contract`() {
        val result = when {
            repoRoot != null && symlinkTarget != null -> {
                val lexical = normalizer.normalize(input)
                if (lexical is PathNormalizationResult.Rejected) {
                    lexical
                } else {
                    normalizer.verifyContainment(repoRoot, symlinkTarget)
                }
            }
            inputKind == "raw_path" -> normalizer.normalize(input)
            inputKind == "uri_path" -> normalizer.normalizeUriPath(input)
            else -> error("Unsupported input_kind '$inputKind' for vector '$id'")
        }

        when (expected) {
            "canonical" -> {
                assertTrue(
                    "Vector '$id' expected Normalized('$canonical') for '$input' ($inputKind), got $result",
                    result is PathNormalizationResult.Normalized,
                )
                assertEquals(
                    "Vector '$id' canonical mismatch",
                    canonical,
                    (result as PathNormalizationResult.Normalized).path,
                )
            }
            "reject" -> {
                assertTrue(
                    "Vector '$id' expected Rejected for '$input' ($inputKind), got $result",
                    result is PathNormalizationResult.Rejected,
                )
                assertEquals(
                    ErrorCode.VALIDATION_FAILED,
                    (result as PathNormalizationResult.Rejected).errorCode,
                )
            }
            else -> error("Unsupported expected value '$expected' for vector '$id'")
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun vectors(): Collection<Array<Any?>> {
            val stream = requireNotNull(
                PathNormalizationVectorsTest::class.java
                    .getResourceAsStream("/schemas/path-normalization-test-vectors.v1.json"),
            ) { "Missing /schemas/path-normalization-test-vectors.v1.json on test classpath" }

            val root = JSONObject(stream.bufferedReader().use { it.readText() })
            val array = root.getJSONArray("vectors")
            require(array.length() > 0) { "Vector list must not be empty" }

            return List(array.length()) { index ->
                val v = array.getJSONObject(index)
                arrayOf(
                    v.getString("id"),
                    v.getString("input_kind"),
                    v.getString("input"),
                    v.getString("expected"),
                    if (v.has("canonical")) v.getString("canonical") else null,
                    if (v.has("repo_root")) v.getString("repo_root") else null,
                    if (v.has("symlink_target")) v.getString("symlink_target") else null,
                )
            }
        }
    }
}
