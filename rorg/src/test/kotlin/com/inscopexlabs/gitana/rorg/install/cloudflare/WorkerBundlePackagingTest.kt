package com.inscopexlabs.gitana.rorg.install.cloudflare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Verifies build-time Worker bundle packaging rules (`Issue 12`, `P4.2`):
 * - All 10 ES modules + `0001_init.sql` exist in `modules/rorg/gateway/`.
 * - `memory-store.mjs` and `test/` are strictly excluded from the packaged module list.
 * - Deterministic SHA-256 manifest verification accepts valid bundles and rejects tampered ones.
 */
class WorkerBundlePackagingTest {

    private fun resolveGatewayRoot(): File {
        val candidates = listOf(
            File("modules/rorg/gateway"),
            File("../modules/rorg/gateway"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate modules/rorg/gateway from ${File(".").absolutePath}")
    }

    @Test
    fun `packaged module list includes all production modules and excludes test or memory store`() {
        val gatewayRoot = resolveGatewayRoot()
        assertEquals(10, WorkerBundle.MODULE_RELATIVE_PATHS.size)
        for (rel in WorkerBundle.MODULE_RELATIVE_PATHS) {
            assertFalse("memory-store.mjs must never be packaged", rel.contains("memory-store"))
            assertFalse("test files must never be packaged", rel.contains("test/"))
            val file = gatewayRoot.resolve("src/$rel")
            assertTrue("Missing gateway module: ${file.path}", file.isFile)
            assertTrue("Empty gateway module: ${file.path}", file.length() > 0L)
        }
        val migration = gatewayRoot.resolve(WorkerBundle.MIGRATION_RELATIVE_PATH)
        assertTrue("Missing migration SQL: ${migration.path}", migration.isFile)
        assertTrue("Empty migration SQL: ${migration.path}", migration.length() > 0L)
    }

    @Test
    fun `manifest verification succeeds for exact checksums and rejects tampered module`() {
        val gatewayRoot = resolveGatewayRoot()
        val rawModules = linkedMapOf<String, ByteArray>()
        val checksums = linkedMapOf<String, String>()
        for (rel in WorkerBundle.MODULE_RELATIVE_PATHS) {
            val bytes = gatewayRoot.resolve("src/$rel").readBytes()
            rawModules[rel] = bytes
            checksums["src/$rel"] = WorkerBundle.sha256Hex(bytes)
        }
        val rawMigration = gatewayRoot.resolve(WorkerBundle.MIGRATION_RELATIVE_PATH).readBytes()
        checksums[WorkerBundle.MIGRATION_RELATIVE_PATH] = WorkerBundle.sha256Hex(rawMigration)

        val aggregate = WorkerBundle.computeAggregateChecksum(checksums)
        val filesJson = checksums.entries
            .sortedBy { it.key }
            .joinToString(",") { "\"${it.key}\":\"${it.value}\"" }
        val manifestJson = """
            {"bundleVersion":"${WorkerBundle.PINNED_BUNDLE_VERSION}","mainModule":"worker.mjs","compatibilityDate":"${WorkerBundle.COMPATIBILITY_DATE}","checksumSha256":"$aggregate","files":{$filesJson}}
        """.trimIndent()

        val verified = WorkerBundle.parseAndVerifyManifest(manifestJson, rawModules, rawMigration)
        assertEquals(WorkerBundle.PINNED_BUNDLE_VERSION, verified.bundleVersion)
        assertEquals(aggregate, verified.checksumSha256)

        // Tamper one byte in worker.mjs and verify rejection
        val tampered = LinkedHashMap(rawModules)
        tampered["worker.mjs"] = (rawModules["worker.mjs"]!! + "\n// tamper".toByteArray())
        try {
            WorkerBundle.parseAndVerifyManifest(manifestJson, tampered, rawMigration)
            throw AssertionError("Expected IOException for tampered module")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("checksum mismatch"))
        }
    }
}
