package com.inscopexlabs.gitana.bbranch.contract

import com.inscopexlabs.gitana.task.contract.TaskContractRegistry
import com.inscopexlabs.gitana.task.contract.TaskRestoreResult
import com.inscopexlabs.gitana.task.contract.TaskValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.1: BTC 1.3 mapping, registry restore, projection, legacy wraps.
 */
class BuildBranchContractTest {

    @Test
    fun btc13_singleBranch_roundTripBytesAndDigest() {
        val document = singleBranchDocument()
        val first = BuildBranchContract.fromBtc13(document, frozenBytes = null, frozenDigest = null)
        val bytes = first.canonicalBytes
        val digest = first.contractSha

        val parsed = Json.parse(bytes.toString(Charsets.UTF_8)).asObject()!!
        val second = BuildBranchContract.fromBtc13(parsed)
        assertEquals(digest, second.contractSha)
        assertEquals(bytes.toString(Charsets.UTF_8), Json.write(second.btcDocument))
    }

    @Test
    fun btc13_dossier_roundTripBytesAndDigest() {
        val document = dossierDocument()
        val contract = BuildBranchContract.fromBtc13(document)
        val digest = contract.contractSha
        val again = BuildBranchContract.fromBtc13(
            Json.parse(contract.canonicalBytes.toString(Charsets.UTF_8)).asObject()!!,
        )
        assertEquals(digest, again.contractSha)
        assertEquals("dossier", again.btcDocument.obj("contract")?.string("profile"))
    }

    @Test
    fun registry_restore_preserves_fields() {
        val registry = TaskContractRegistry()
        assertTrue(registry.register(BuildBranchContract.TYPE_ID, BuildBranchContract.FACTORY))

        val original = BuildBranchContract.fromBtc13(singleBranchDocument())
        val result = registry.restore(
            typeId = BuildBranchContract.TYPE_ID,
            typeVersion = BuildBranchContract.TYPE_VERSION,
            core = original.core,
            fields = original.extensionFields(),
        )
        assertTrue(result is TaskRestoreResult.Restored)
        val restored = (result as TaskRestoreResult.Restored).contract as BuildBranchContract
        assertEquals(original.core, restored.core)
        assertEquals(original.extensionFields(), restored.extensionFields())
        assertEquals(original.typeId, restored.typeId)
    }

    @Test
    fun projection_maps_task_core_fields() {
        val contract = BuildBranchContract.fromBtc13(singleBranchDocument())
        val core = contract.core
        assertEquals("task-abc123def456", core.taskId)
        assertEquals("github:1:operator", core.createdBy)
        assertEquals("Demo task", core.title)
        assertTrue(core.deliverables.isNotEmpty())
        assertTrue(core.acceptance.isNotEmpty())
        assertTrue(core.authority.allowedOperations.contains("repository.read"))
        assertTrue(core.authority.allowedOperations.contains("repository.write_approved_paths"))
        assertEquals("artifacts/out.txt", core.deliverables.first().destination)
    }

    @Test
    fun frozen_digest_is_stable_and_stored() {
        val document = singleBranchDocument()
        val bytes = Json.write(document).toByteArray(Charsets.UTF_8)
        val digest = sha256Hex(bytes)
        val frozen = BuildBranchContract.fromBtc13(
            document = document,
            frozenBytes = bytes,
            frozenDigest = digest,
        )
        assertEquals(digest, frozen.contractSha)
        assertEquals(digest, (frozen.extensionFields()[BuildBranchContract.EXT_CANONICAL_DIGEST] as TaskValue.Text).value)
    }

    @Test
    fun legacy_11_wrap_keeps_bytes_and_is_flagged() {
        val legacyJson = """
            {"contract":{"name":"build-task","version":"1.1"},"task":{"task_id":"task-legacy11xxxx","execution_id":"exec-1","attempt":1,"title":"Legacy","objective":"Do work","success_criteria":["Done"]},"repository":{"provider":"github","repository":"owner/repo","branch":"bbranch/task-legacy11xxxx","base_revision":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","template_revision":"1"},"policy":{"approved_write_paths":["artifacts/"],"denied_paths":[".git/"],"protected_actions":[]},"delivery":{"mode":"outputs_only","transport":{"allowed":["git_push"],"preferred":"git_push","fallback_order":["git_push"]},"required_artifacts":[{"path":"artifacts/out.txt","required":true}],"limits":{"max_total_bytes":1000},"archive_before_cleanup":true},"execution":{"max_duration_seconds":3600,"max_attempts":1}}
        """.trimIndent().replace("\n", "")
        // Re-canonicalise with our writer so keys sort
        val document = Json.parse(legacyJson).asObject()!!
        val bytes = Json.write(document).toByteArray(Charsets.UTF_8)
        val digestBefore = sha256Hex(bytes)

        val wrapped = BuildBranchContract.wrapLegacy("1.1", bytes)
        assertEquals(digestBefore, wrapped.contractSha)
        assertEquals(bytes.toList(), wrapped.canonicalBytes.toList())
        assertTrue(wrapped.isLegacyReadOnly)

        val issues = wrapped.validate()
        assertTrue(
            "legacy 1.1 must be flagged, issues=$issues",
            issues.any { it.field.contains("version") || it.field == "createdBy" || it.code.name.contains("MISSING") || it.code.name.contains("UNSUPPORTED") },
        )
    }

    @Test
    fun legacy_12_wrap_digest_unchanged() {
        val document = Json.parse(minimal12Json()).asObject()!!
        val bytes = Json.write(document).toByteArray(Charsets.UTF_8)
        val digest = sha256Hex(bytes)
        val wrapped = BuildBranchContract.wrapLegacy("1.2", bytes)
        assertEquals(digest, wrapped.contractSha)
        assertEquals("1.2", wrapped.btcWireVersion)
        assertTrue(wrapped.isLegacyReadOnly)
    }

    @Test
    fun invalid_13_refused() {
        val bad = JsonValue.Obj(
            mapOf(
                "contract" to JsonValue.Obj(
                    mapOf(
                        "name" to JsonValue.Text("build-task"),
                        "version" to JsonValue.Text("1.3"),
                        "profile" to JsonValue.Text("single_branch"),
                        "created_by" to JsonValue.Text("github:1:op"),
                        "created_at" to JsonValue.Text("2026-12-13T00:00:00Z"),
                    ),
                ),
                // missing required blocks
            ),
        )
        val contract = BuildBranchContract.fromBtc13(bad)
        val issues = contract.validate()
        assertTrue(issues.isNotEmpty())
    }

    private fun singleBranchDocument(): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "contract" to JsonValue.Obj(
                linkedMapOf(
                    "name" to JsonValue.Text("build-task"),
                    "version" to JsonValue.Text("1.3"),
                    "profile" to JsonValue.Text("single_branch"),
                    "created_by" to JsonValue.Text("github:1:operator"),
                    "created_at" to JsonValue.Text("2026-12-13T12:00:00Z"),
                ),
            ),
            "task" to JsonValue.Obj(
                linkedMapOf(
                    "task_id" to JsonValue.Text("task-abc123def456"),
                    "title" to JsonValue.Text("Demo task"),
                    "objective" to JsonValue.Text("Produce an output file"),
                    "success_criteria" to JsonValue.Arr(listOf(JsonValue.Text("Output exists"))),
                ),
            ),
            "repository" to JsonValue.Obj(
                linkedMapOf(
                    "provider" to JsonValue.Text("github"),
                    "repository" to JsonValue.Text("owner/repo"),
                    "branch" to JsonValue.Text("bbranch/task-abc123def456"),
                    "base_sha" to JsonValue.Text("0123456789abcdef0123456789abcdef01234567"),
                    "template_revision" to JsonValue.Text("1"),
                ),
            ),
            "policy" to JsonValue.Obj(
                linkedMapOf(
                    "approved_write_paths" to JsonValue.Arr(listOf(JsonValue.Text("artifacts/"))),
                    "denied_paths" to JsonValue.Arr(
                        listOf(
                            JsonValue.Text(".git/"),
                            JsonValue.Text(".github/workflows/"),
                            JsonValue.Text(".bbranch/"),
                        ),
                    ),
                    "protected_actions" to JsonValue.Arr(emptyList()),
                ),
            ),
            "execution" to JsonValue.Obj(
                linkedMapOf(
                    "max_duration_seconds" to JsonValue.Num("3600"),
                    "max_attempts" to JsonValue.Num("1"),
                ),
            ),
            "delivery" to JsonValue.Obj(
                linkedMapOf(
                    "mode" to JsonValue.Text("outputs_only"),
                    "transport" to JsonValue.Obj(
                        linkedMapOf(
                            "allowed" to JsonValue.Arr(listOf(JsonValue.Text("git_push"))),
                            "preferred" to JsonValue.Text("git_push"),
                            "fallback_order" to JsonValue.Arr(listOf(JsonValue.Text("git_push"))),
                        ),
                    ),
                    "required_artifacts" to JsonValue.Arr(
                        listOf(
                            JsonValue.Obj(
                                linkedMapOf(
                                    "path" to JsonValue.Text("artifacts/out.txt"),
                                    "required" to JsonValue.Bool(true),
                                    "description" to JsonValue.Text("Output"),
                                ),
                            ),
                        ),
                    ),
                    "limits" to JsonValue.Obj(linkedMapOf("max_total_bytes" to JsonValue.Num("10000"))),
                    "archive_before_cleanup" to JsonValue.Bool(true),
                ),
            ),
        ),
    )

    private fun dossierDocument(): JsonValue.Obj {
        val base = singleBranchDocument().fields.toMutableMap()
        val contract = (base["contract"] as JsonValue.Obj).fields.toMutableMap()
        contract["profile"] = JsonValue.Text("dossier")
        base["contract"] = JsonValue.Obj(contract)
        val repository = (base["repository"] as JsonValue.Obj).fields.toMutableMap()
        repository["repository_id"] = JsonValue.Text("R_kgDOTestRepo0001")
        repository["branch"] = JsonValue.Text("task/task-abc123def456")
        base["repository"] = JsonValue.Obj(repository)
        val delivery = (base["delivery"] as JsonValue.Obj).fields.toMutableMap()
        delivery["mode"] = JsonValue.Text("pull_request")
        delivery["transport"] = JsonValue.Obj(
            linkedMapOf(
                "allowed" to JsonValue.Arr(listOf(JsonValue.Text("unified_diff_v1"))),
                "preferred" to JsonValue.Text("unified_diff_v1"),
                "fallback_order" to JsonValue.Arr(listOf(JsonValue.Text("unified_diff_v1"))),
            ),
        )
        delivery["reports_schema"] = JsonValue.Text("exit-report/v1")
        delivery["limits"] = JsonValue.Obj(
            linkedMapOf(
                "max_total_bytes" to JsonValue.Num("10000"),
                "max_patch_bytes" to JsonValue.Num("5000"),
                "max_patch_files" to JsonValue.Num("20"),
            ),
        )
        base["delivery"] = JsonValue.Obj(delivery)
        val policy = (base["policy"] as JsonValue.Obj).fields.toMutableMap()
        policy["denied_paths"] = JsonValue.Arr(
            listOf(
                JsonValue.Text(".git/"),
                JsonValue.Text(".github/workflows/"),
                JsonValue.Text(".bbranch/"),
                JsonValue.Text(".build-branch/"),
            ),
        )
        base["policy"] = JsonValue.Obj(policy)
        base["dependencies"] = JsonValue.Arr(emptyList())
        base["budgets"] = JsonValue.Obj(emptyMap())
        base["dossier"] = JsonValue.Obj(
            linkedMapOf(
                "categories" to JsonValue.Obj(emptyMap()),
            ),
        )
        base["context"] = JsonValue.Obj(emptyMap())
        base["acceptance"] = JsonValue.Obj(
            linkedMapOf(
                "criteria" to JsonValue.Arr(listOf(JsonValue.Text("Meets invariants"))),
                "checkable_invariants" to JsonValue.Arr(emptyList()),
            ),
        )
        return JsonValue.Obj(base)
    }

    private fun minimal12Json(): String = Json.write(
        JsonValue.Obj(
            linkedMapOf(
                "contract" to JsonValue.Obj(
                    linkedMapOf(
                        "name" to JsonValue.Text("build-task"),
                        "version" to JsonValue.Text("1.2"),
                        "created_by" to JsonValue.Text("github:1:operator"),
                        "created_at" to JsonValue.Text("2026-12-13T12:00:00Z"),
                    ),
                ),
                "task" to JsonValue.Obj(
                    linkedMapOf(
                        "task_id" to JsonValue.Text("task-abc123def456"),
                        "title" to JsonValue.Text("Dossier"),
                        "objective" to JsonValue.Text("Work"),
                        "success_criteria" to JsonValue.Arr(listOf(JsonValue.Text("Done"))),
                    ),
                ),
                "repository" to JsonValue.Obj(
                    linkedMapOf(
                        "provider" to JsonValue.Text("github"),
                        "repository" to JsonValue.Text("owner/repo"),
                        "repository_id" to JsonValue.Text("R_kgDOTest"),
                        "branch" to JsonValue.Text("task/task-abc123def456"),
                        "base_sha" to JsonValue.Text("0123456789abcdef0123456789abcdef01234567"),
                        "template_revision" to JsonValue.Text("1"),
                    ),
                ),
                "policy" to JsonValue.Obj(
                    linkedMapOf(
                        "approved_write_paths" to JsonValue.Arr(listOf(JsonValue.Text("response/"))),
                        "denied_paths" to JsonValue.Arr(listOf(JsonValue.Text(".git/"))),
                        "protected_actions" to JsonValue.Arr(emptyList()),
                    ),
                ),
                "execution" to JsonValue.Obj(
                    linkedMapOf(
                        "max_duration_seconds" to JsonValue.Num("3600"),
                        "max_attempts" to JsonValue.Num("1"),
                    ),
                ),
                "delivery" to JsonValue.Obj(
                    linkedMapOf(
                        "mode" to JsonValue.Text("pull_request"),
                        "transport" to JsonValue.Obj(
                            linkedMapOf(
                                "allowed" to JsonValue.Arr(listOf(JsonValue.Text("unified_diff_v1"))),
                                "preferred" to JsonValue.Text("unified_diff_v1"),
                                "fallback_order" to JsonValue.Arr(listOf(JsonValue.Text("unified_diff_v1"))),
                            ),
                        ),
                        "required_artifacts" to JsonValue.Arr(
                            listOf(
                                JsonValue.Obj(
                                    linkedMapOf(
                                        "path" to JsonValue.Text("response/out.diff"),
                                        "required" to JsonValue.Bool(true),
                                    ),
                                ),
                            ),
                        ),
                        "limits" to JsonValue.Obj(linkedMapOf("max_total_bytes" to JsonValue.Num("10000"))),
                        "archive_before_cleanup" to JsonValue.Bool(true),
                    ),
                ),
            ),
        ),
    )
}
