package com.inscopexlabs.gitana.rorg.install.cloudflare

import android.content.Context
import java.io.IOException

/**
 * Packaged Cloudflare Worker ES-module bundle + D1 schema migration SQL
 * generated directly from `modules/rorg/gateway/` at build time.
 */
data class WorkerBundle(
    /** Map of relative Worker module path (e.g. `worker.mjs`, `adapters/cloudflare-d1-store.mjs`) to UTF-8 JS source. */
    val modules: Map<String, String>,
    val migrationSql: String,
    val mainModule: String = MAIN_MODULE,
    val compatibilityDate: String = COMPATIBILITY_DATE,
) {
    /** Split SQL migration into individual non-empty statements, stripping `--` line comments. */
    fun migrationStatements(): List<String> = splitSqlStatements(migrationSql)

    companion object {
        const val MAIN_MODULE = "worker.mjs"
        const val COMPATIBILITY_DATE = "2026-12-01"
        const val ASSET_ROOT = "rorg_gateway"

        val MODULE_RELATIVE_PATHS = listOf(
            "worker.mjs",
            "gateway.mjs",
            "control-plane.mjs",
            "data-plane.mjs",
            "github-adapter.mjs",
            "crypto.mjs",
            "validation.mjs",
            "response.mjs",
            "types.mjs",
            "adapters/cloudflare-d1-store.mjs",
        )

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
    }
}

/**
 * Loads the packaged RORG Worker bundle from Android assets.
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
        val modules = LinkedHashMap<String, String>(WorkerBundle.MODULE_RELATIVE_PATHS.size)
        for (modulePath in WorkerBundle.MODULE_RELATIVE_PATHS) {
            val assetPath = "${WorkerBundle.ASSET_ROOT}/src/$modulePath"
            val source = assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (source.isBlank()) {
                throw IOException("Packaged Worker module is empty: $assetPath")
            }
            modules[modulePath] = source
        }
        val migrationAssetPath = "${WorkerBundle.ASSET_ROOT}/migrations/0001_init.sql"
        val migrationSql = assets.open(migrationAssetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        if (migrationSql.isBlank()) {
            throw IOException("Packaged D1 migration SQL is empty: $migrationAssetPath")
        }
        return WorkerBundle(modules = modules, migrationSql = migrationSql)
    }
}
