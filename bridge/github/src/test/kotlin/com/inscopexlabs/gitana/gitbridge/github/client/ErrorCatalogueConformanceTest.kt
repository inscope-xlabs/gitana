package com.inscopexlabs.gitana.gitbridge.github.client

import com.inscopexlabs.gitana.gitbridge.contracts.error.BridgeError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Every error the C2 files build agrees with `schemas/error.v1.json` (spec 11.1, RTB-D16). */
class ErrorCatalogueConformanceTest {

    private val catalogue: JsonObject = Json.parseToJsonElement(
        checkNotNull(javaClass.getResourceAsStream("/schemas/error.v1.json"))
            .bufferedReader()
            .use { it.readText() },
    ).jsonObject.getValue("x-catalog").jsonObject

    @Test
    fun everyMappedStatusMatchesTheCatalogue() {
        val headerSets = listOf(
            emptyMap(),
            mapOf("retry-after" to "1"),
            mapOf("x-ratelimit-remaining" to "0"),
        )
        for (status in 100..599) {
            for (headers in headerSets) {
                assertConforms(UpstreamErrorMapper.map(status, headers))
            }
        }
    }

    @Test
    fun everyAdapterFailureMatchesTheCatalogue() {
        listOf(
            GitHubFailure.validation("m"),
            GitHubFailure.malformed("m"),
            GitHubFailure.unsupportedContent("m"),
            GitHubFailure.payloadTooLarge("m"),
            GitHubFailure.notFound("m"),
            GitHubFailure.conflict("m"),
        ).forEach { assertConforms(it.error) }
    }

    @Test
    fun aMappedFailureCarriesRetryAfterAndTheWriteFlag() {
        val response = GitHubResponse(429, mapOf("retry-after" to "9"), "private body")

        val read = UpstreamErrorMapper.failure(response)
        val write = UpstreamErrorMapper.failure(response, writeSent = true)

        assertEquals(9L, read.retryAfterSeconds)
        assertFalse(read.dispatched)
        assertEquals(true, write.dispatched)
        assertFalse(read.error.message.contains("private body"))
        assertNull(UpstreamErrorMapper.failure(GitHubResponse(409, emptyMap(), "")).retryAfterSeconds)
    }

    private fun assertConforms(error: BridgeError) {
        val entry = catalogue.getValue(error.code.name).jsonObject
        fun field(name: String) = entry.getValue(name).jsonPrimitive.content
        val label = error.code.name
        assertEquals(label, field("category"), error.category.name)
        assertEquals(label, field("http_status"), error.httpStatus.toString())
        assertEquals(label, field("retryable"), error.retryable.toString())
        assertEquals(label, field("execution_state"), error.executionState.name)
    }
}
