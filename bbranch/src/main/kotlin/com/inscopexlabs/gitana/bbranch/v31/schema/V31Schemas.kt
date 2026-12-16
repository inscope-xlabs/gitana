package com.inscopexlabs.gitana.bbranch.v31.schema

/**
 * The normative schemas of the POC v3.1 model.
 *
 * The schema documents are the ones that the Phase 0 specification published under
 * docs/build-branch/v3.1/schemas. The build of the module packages that directory into the
 * resources of the module, so that the device validates against the very documents that the
 * repository publishes and the two can never drift apart.
 */
object V31Schemas {

    /** The schema of the contract of a v3.1 task. */
    const val BTC_12: String = "btc-1.2-v3.1.schema.json"

    /** The schema of BTC 1.3, which carries the dossier profile. */
    const val BTC_13: String = "btc-1.3.schema.json"

    /** The schema of the context manifest of a dossier. */
    const val CONTEXT_MANIFEST: String = "context-manifest-v1.schema.json"

    /** The schema of the exit report of a response. */
    const val EXIT_REPORT: String = "exit-report-v1.schema.json"

    /** The schema of the trusted baseline record of a task. */
    const val TASK_BASELINE: String = "task-baseline-record-v1.schema.json"

    private val compiled = mutableMapOf<String, CompiledSchema>()

    /**
     * Loads and compiles a schema.
     *
     * @param name the file name of the schema.
     * @throws IllegalStateException when the schema is not packaged with the module.
     */
    fun load(name: String): CompiledSchema = synchronized(compiled) {
        compiled.getOrPut(name) { CompiledSchema.compile(read(name)) }
    }

    private fun read(name: String): String {
        val stream = V31Schemas::class.java.classLoader?.getResourceAsStream(name)
            ?: throw IllegalStateException("The schema " + name + " is not packaged with the module.")
        return stream.bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
    }
}
