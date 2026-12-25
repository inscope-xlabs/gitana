package com.inscopexlabs.gitana.bbranch.v31.transfer

import com.inscopexlabs.gitana.bbranch.contract.Json
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.array
import com.inscopexlabs.gitana.bbranch.contract.asObject
import com.inscopexlabs.gitana.bbranch.contract.asString
import com.inscopexlabs.gitana.bbranch.contract.jsonArray
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.string
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The directory of the operators, held in the private storage of the app.
 *
 * The directory is the authorisation half of the sign-off, so it is a decision that the
 * operator takes explicitly and not a decision that the app takes on its own. The
 * directory is therefore **empty by default**: the file is absent until an operator is
 * configured, and an absent directory grants nothing. The authenticated user of the app
 * is never added to it automatically, because being able to sign in is not the same as
 * being allowed to sign a response off.
 *
 * The file holds the subject of every operator and the roles that the subject holds:
 *
 * ```json
 * {
 *   "version": "1",
 *   "operators": [
 *     { "subject": "github:9876543:octocat", "roles": ["SIGNER", "RESOLVER"] }
 *   ]
 * }
 * ```
 *
 * The subject is the stable identifier of the operator at the provider, in the form
 * `provider:id:login`, so that a decision is bound to the operator and not to a login
 * that the operator may change.
 *
 * @property file the file of the directory, in the private storage of the app.
 * @property dispatcher the dispatcher that reads and writes the file.
 */
class FileOperatorDirectory(
    private val file: File,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OperatorDirectory, OperatorAdministration {

    override suspend fun rolesOf(subject: String): Set<OperatorRole> = withContext(dispatcher) {
        withDirectoryLock { entries()[subject] ?: emptySet() }
    }

    override suspend fun maySignOff(subject: String): Boolean = OperatorRole.SIGNER in rolesOf(subject)

    override suspend fun mayResolve(subject: String): Boolean = OperatorRole.RESOLVER in rolesOf(subject)

    override suspend fun isEmpty(): Boolean = withContext(dispatcher) {
        withDirectoryLock { entries().values.none { roles -> roles.isNotEmpty() } }
    }

    /**
     * Grants a role to an operator and writes the directory into the private storage.
     *
     * The grant is written by the operator that the app trusts to configure the
     * directory. Nothing in the app calls this method on its own.
     *
     * @param subject the subject of the operator, in the `provider:id:login` form.
     * @param role the role that the operator holds.
     */
    override suspend fun grant(subject: String, role: OperatorRole) = withContext(dispatcher) {
        if (subject.isBlank()) {
            throw IllegalArgumentException("The subject of an operator may not be blank.")
        }
        withDirectoryLock {
            val current = entries().toMutableMap()
            current[subject] = (current[subject] ?: emptySet()) + role
            write(current)
        }
    }

    /**
     * The directory as it is stored.
     *
     * An absent file is an empty directory. A file that cannot be read is a failure and
     * not an empty directory, so that a broken directory never grants anything by
     * accident and never hides itself.
     */
    private fun entries(): Map<String, Set<OperatorRole>> {
        if (!file.exists()) {
            return emptyMap()
        }
        val text = file.readText()
        if (text.isBlank()) {
            return emptyMap()
        }
        val document = Json.parse(text).asObject()
            ?: throw IOException("The operator directory " + file.name + " is not a JSON object.")
        val operators = document.array("operators") ?: return emptyMap()
        val result = linkedMapOf<String, MutableSet<OperatorRole>>()
        for (operator in operators) {
            val entry = operator.asObject() ?: continue
            val subject = entry.string("subject") ?: continue
            val roles = entry.array("roles").orEmpty().mapNotNull { item ->
                val name = item.asString() ?: return@mapNotNull null
                OperatorRole.entries.firstOrNull { role -> role.name == name }
            }.toSet()
            result.getOrPut(subject) { mutableSetOf() }.addAll(roles)
        }
        return result.mapValues { entry -> entry.value.toSet() }
    }

    /** Writes the directory into the private storage of the app. */
    private fun write(entries: Map<String, Set<OperatorRole>>) {
        val operators = entries.entries.sortedBy { entry -> entry.key }.map { entry ->
            jsonObject(
                "subject" to JsonValue.Text(entry.key),
                "roles" to jsonArray(
                    entry.value.sortedBy { role -> role.name }.map { role -> JsonValue.Text(role.name) },
                ),
            )
        }
        val document = jsonObject(
            "version" to JsonValue.Text("1"),
            "operators" to jsonArray(operators),
        )
        val parent = file.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("The folder of the operator directory could not be created.")
        }
        val tmpDir = parent ?: File(".")
        val tmp = File(tmpDir, "${file.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(Json.write(document).toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(file)) {
                throw IOException("The operator directory ${file.name} could not be updated atomically.")
            }
        } catch (error: Exception) {
            tmp.delete()
            throw error
        }
    }

    private fun <T> withDirectoryLock(block: () -> T): T {
        val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val monitor = MONITORS.computeIfAbsent(key) { Any() }
        return synchronized(monitor) { block() }
    }

    private companion object {
        val MONITORS = ConcurrentHashMap<String, Any>()
    }
}
