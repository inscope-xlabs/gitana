package com.inscopexlabs.gitana.rorg.install.cloudflare

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Packaged Cloudflare Worker ES-module bundle + D1 schema migration SQL
 * generated directly from `modules/rorg/gateway/` at build time with a
 * build-time SHA-256 manifest (`Issue 12`, `P1.4` §3.1).
 */
data class WorkerBundle(
    /** Map of relative Worker module path (e.g. `worker.mjs`, `adapters/cloudflare-d1-store.mjs`) to UTF-8 JS source. */
    val modules: Map<String, String>,
    val migrationSql: String,
    val mainModule: String = MAIN_MODULE,
    val compatibilityDate: String = COMPATIBILITY_DATE,
    val bundleVersion: String = PINNED_BUNDLE_VERSION,
    val checksumSha256: String = "",
    val fileChecksums: Map<String, String> = emptyMap(),
) {
    /** Split SQL migration into individual non-empty statements, stripping `--` line comments. */
    fun migrationStatements(): List<String> = splitSqlStatements(migrationSql)

    companion object {
        const val MAIN_MODULE = "worker.mjs"
        const val COMPATIBILITY_DATE = "2026-12-01"
        const val PINNED_BUNDLE_VERSION = "1.0.0"
        const val ASSET_ROOT = "rorg_gateway"
        const val MANIFEST_FILE = "bundle-manifest.json"
        const val MIGRATION_RELATIVE_PATH = "migrations/0001_init.sql"

        val MODULE_RELATIVE_PATHS = listOf(
            "worker.mjs",
            "gateway.mjs",
            "control-plane.mjs",
            "data-plane.mjs",
            "data-plane-text.mjs",
            "github-adapter.mjs",
            "pat-verifier.mjs",
            "crypto.mjs",
            "validation.mjs",
            "response.mjs",
            "types.mjs",
            "adapters/cloudflare-d1-store.mjs",
        )

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        fun sha256Hex(content: String): String =
            sha256Hex(content.toByteArray(StandardCharsets.UTF_8))

        fun computeAggregateChecksum(fileChecksums: Map<String, String>): String {
            val canonical = fileChecksums.entries
                .sortedBy { it.key }
                .joinToString("\n") { "${it.key}:${it.value}" }
            return sha256Hex(canonical)
        }

        fun splitSqlStatements(sql: String): List<String> {
            val withoutComments = sql
                .lineSequence()
                .filterNot { it.trimStart().startsWith("--") }
                .joinToString("\n")
            return withoutComments
                .split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        /**
         * Verifies the packaged bundle files against `bundle-manifest.json`.
         * Throws [IOException] on any missing file, version mismatch, or checksum drift.
         */
        fun parseAndVerifyManifest(
            manifestJson: String,
            rawModules: Map<String, ByteArray>,
            rawMigration: ByteArray,
        ): VerifiedManifest {
            val manifest = runCatching { JSONObject(manifestJson) }.getOrElse {
                throw IOException("Packaged Worker bundle manifest is malformed JSON.", it)
            }
            val bundleVersion = manifest.optString("bundleVersion").trim()
            if (bundleVersion.isEmpty()) {
                throw IOException("Packaged Worker bundle manifest is missing bundleVersion.")
            }
            val expectedAggregate = manifest.optString("checksumSha256").trim().lowercase()
            if (expectedAggregate.length != 64) {
                throw IOException("Packaged Worker bundle manifest has invalid checksumSha256.")
            }
            val filesObj = manifest.optJSONObject("files")
                ?: throw IOException("Packaged Worker bundle manifest is missing files map.")

            val actualChecksums = linkedMapOf<String, String>()
            for (modulePath in MODULE_RELATIVE_PATHS) {
                val manifestKey = "src/$modulePath"
                val bytes = rawModules[modulePath]
                    ?: throw IOException("Missing packaged Worker module: $manifestKey")
                val expectedFileHash = filesObj.optString(manifestKey).trim().lowercase()
                if (expectedFileHash.length != 64) {
                    throw IOException("Bundle manifest missing checksum for $manifestKey.")
                }
                val actualFileHash = sha256Hex(bytes)
                if (actualFileHash != expectedFileHash) {
                    throw IOException(
                        "Bundle checksum mismatch for $manifestKey (expected $expectedFileHash, got $actualFileHash).",
                    )
                }
                actualChecksums[manifestKey] = actualFileHash
            }

            val expectedMigHash = filesObj.optString(MIGRATION_RELATIVE_PATH).trim().lowercase()
            if (expectedMigHash.length != 64) {
                throw IOException("Bundle manifest missing checksum for $MIGRATION_RELATIVE_PATH.")
            }
            val actualMigHash = sha256Hex(rawMigration)
            if (actualMigHash != expectedMigHash) {
                throw IOException(
                    "Bundle checksum mismatch for $MIGRATION_RELATIVE_PATH (expected $expectedMigHash, got $actualMigHash).",
                )
            }
            actualChecksums[MIGRATION_RELATIVE_PATH] = actualMigHash

            val actualAggregate = computeAggregateChecksum(actualChecksums)
            if (actualAggregate != expectedAggregate) {
                throw IOException(
                    "Bundle aggregate checksum mismatch (expected $expectedAggregate, got $actualAggregate).",
                )
            }

            return VerifiedManifest(
                bundleVersion = bundleVersion,
                mainModule = manifest.optString("mainModule", MAIN_MODULE),
                compatibilityDate = manifest.optString("compatibilityDate", COMPATIBILITY_DATE),
                checksumSha256 = actualAggregate,
                fileChecksums = actualChecksums,
            )
        }
    }
}

data class VerifiedManifest(
    val bundleVersion: String,
    val mainModule: String,
    val compatibilityDate: String,
    val checksumSha256: String,
    val fileChecksums: Map<String, String>,
)

/**
 * Loads the packaged RORG Worker bundle from Android assets and verifies its
 * pinned build-time SHA-256 manifest before deployment (`Issue 12`).
 * `open` with a no-arg subclass constructor so JVM unit tests inject a fake bundle cleanly.
 */
open class WorkerBundleLoader private constructor(
    private val appContext: Context?,
    @Suppress("UNUSED_PARAMETER") testFake: Boolean,
) {
    constructor(context: Context) : this(context.applicationContext, false)
    protected constructor() : this(null, true)

    open fun load(): WorkerBundle {
        val ctx = checkNotNull(appContext) {
            "WorkerBundleLoader was constructed without a Context; override load() in fakes."
        }
        val assets = ctx.assets
        val rawModules = LinkedHashMap<String, ByteArray>(WorkerBundle.MODULE_RELATIVE_PATHS.size)
        val modules = LinkedHashMap<String, String>(WorkerBundle.MODULE_RELATIVE_PATHS.size)
        for (modulePath in WorkerBundle.MODULE_RELATIVE_PATHS) {
            val assetPath = "${WorkerBundle.ASSET_ROOT}/src/$modulePath"
            val bytes = assets.open(assetPath).use { it.readBytes() }
            if (bytes.isEmpty()) {
                throw IOException("Packaged Worker module is empty: $assetPath")
            }
            rawModules[modulePath] = bytes
            modules[modulePath] = bytes.toString(Charsets.UTF_8)
        }
        val migrationAssetPath = "${WorkerBundle.ASSET_ROOT}/${WorkerBundle.MIGRATION_RELATIVE_PATH}"
        val rawMigration = assets.open(migrationAssetPath).use { it.readBytes() }
        if (rawMigration.isEmpty()) {
            throw IOException("Packaged D1 migration SQL is empty: $migrationAssetPath")
        }
        val manifestAssetPath = "${WorkerBundle.ASSET_ROOT}/${WorkerBundle.MANIFEST_FILE}"
        val manifestJson = assets.open(manifestAssetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val verified = WorkerBundle.parseAndVerifyManifest(
            manifestJson = manifestJson,
            rawModules = rawModules,
            rawMigration = rawMigration,
        )
        return WorkerBundle(
            modules = modules,
            migrationSql = rawMigration.toString(Charsets.UTF_8),
            mainModule = verified.mainModule,
            compatibilityDate = verified.compatibilityDate,
            bundleVersion = verified.bundleVersion,
            checksumSha256 = verified.checksumSha256,
            fileChecksums = verified.fileChecksums,
        )
    }
}
