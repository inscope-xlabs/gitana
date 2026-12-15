package com.inscopexlabs.gitana.bbranch.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The validation of the contract decides what the operator may publish, so every refusal
 * of the plan has to be covered.
 */
class ContractValidatorTest {

    private val validator = ContractValidator()

    private fun codes(contract: BuildTaskContract): List<ContractIssueCode> =
        validator.validate(contract).map { it.code }

    @Test
    fun `a valid contract passes`() {
        assertTrue(validator.validate(ContractFixtures.valid()).isEmpty())
    }

    @Test
    fun `a contract without a deliverable is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(delivery = it.delivery.copy(requiredArtifacts = emptyList()))
        }

        assertEquals(listOf(ContractIssueCode.NO_DELIVERABLES), codes(contract))
    }

    @Test
    fun `a contract without a success criterion is refused because BTC 1_3 needs one`() {
        val contract = ContractFixtures.valid().let {
            it.copy(task = it.task.copy(successCriteria = emptyList()))
        }

        assertEquals(listOf(ContractIssueCode.NO_SUCCESS_CRITERIA), codes(contract))
    }

    @Test
    fun `two deliverables with the same path are refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first(),
                        it.delivery.requiredArtifacts.first().copy(description = "again"),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.DUPLICATE_PATH))
    }

    @Test
    fun `a difference in the case is a duplicate as well`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first(),
                        it.delivery.requiredArtifacts.first().copy(path = "SRC/MAIN/KOTLIN/HELLO.KT"),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.DUPLICATE_PATH))
    }

    @Test
    fun `an unsafe path is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first().copy(path = "../../etc/passwd"),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.PATH_UNSAFE))
    }

    @Test
    fun `a path outside the approved write paths is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first().copy(path = "docs/notes.md"),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.PATH_OUTSIDE_APPROVED))
    }

    @Test
    fun `a path inside a denied location is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                policy = it.policy.copy(approvedWritePaths = listOf(".github/workflows/")),
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first().copy(path = ".github/workflows/ci.yml"),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.PATH_DENIED))
    }

    @Test
    fun `a validator that is not known is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first().copy(validation = listOf("kotlin-parse")),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.UNKNOWN_VALIDATOR))
    }

    @Test
    fun `a size cap above the total cap is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        it.delivery.requiredArtifacts.first().copy(maxBytes = 100L * 1024L * 1024L),
                    ),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.MAX_BYTES_ABOVE_CAP))
    }

    @Test
    fun `an empty transport allowlist is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    transport = TransportBlock(allowed = emptyList(), preferred = ""),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.EMPTY_TRANSPORT))
    }

    @Test
    fun `a transport that is not known is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    transport = TransportBlock(allowed = listOf("carrier_pigeon"), preferred = "carrier_pigeon"),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.UNKNOWN_TRANSPORT))
    }

    @Test
    fun `an unsupported major version is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(contract = it.contract.copy(version = "2.0"))
        }

        assertTrue(codes(contract).contains(ContractIssueCode.UNSUPPORTED_MAJOR_VERSION))
    }

    @Test
    fun `a newer minor version is refused, because an unknown field has to fail closed`() {
        val contract = ContractFixtures.valid().let {
            it.copy(contract = it.contract.copy(version = "1.9"))
        }

        assertTrue(codes(contract).contains(ContractIssueCode.UNSUPPORTED_MINOR_VERSION))
    }

    @Test
    fun `a branch that Gitana did not name is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(repository = it.repository.copy(branch = "main"))
        }

        assertTrue(codes(contract).contains(ContractIssueCode.BRANCH_NOT_ALLOWED))
    }

    @Test
    fun `a deliverable without a media type is refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(it.delivery.requiredArtifacts.first().copy(mediaType = null)),
                ),
            )
        }

        assertTrue(codes(contract).contains(ContractIssueCode.MEDIA_TYPE_MISSING))
    }

    @Test
    fun `every issue names the field and offers a fix`() {
        val contract = ContractFixtures.valid().let {
            it.copy(delivery = it.delivery.copy(requiredArtifacts = emptyList()))
        }

        val issues = validator.validate(contract)

        assertTrue(issues.isNotEmpty())
        issues.forEach { issue ->
            assertNotNull(issue.field)
            assertTrue(issue.message.isNotEmpty())
            assertNotNull(issue.fix)
            assertNotNull(issue.step)
        }
    }

    @Test
    fun `the digest of a contract is stable`() {
        val contract = ContractFixtures.valid()

        assertEquals(contract.digest(), contract.digest())
        assertEquals(64, contract.digest().length)
    }

    @Test
    fun `a contract survives a round trip with the same digest`() {
        val contract = ContractFixtures.valid()

        val outcome = BuildTaskContract.parse(contract.canonicalJson())

        assertTrue(outcome.issues.isEmpty())
        assertEquals(contract.digest(), outcome.contract!!.digest())
    }

    @Test
    fun `a contract that names an unknown security field is refused`() {
        val text = """{"contract":{"name":"build-task","version":"1.1"},"policy":{"secret_mode":true}}"""

        val outcome = BuildTaskContract.parse(text)

        assertTrue(outcome.issues.any { it.code == ContractIssueCode.UNKNOWN_SECURITY_FIELD })
    }

    @Test
    fun `a contract that is not a document is refused`() {
        val outcome = BuildTaskContract.parse("not json")

        assertEquals(null, outcome.contract)
        assertEquals(ContractIssueCode.MALFORMED_CONTRACT, outcome.issues.first().code)
    }

    @Test
    fun `the string shorthand of a deliverable stays a required deliverable`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    requiredArtifacts = listOf(
                        Deliverable(path = "docs/notes.md", mediaType = "text/markdown"),
                    ),
                ),
                policy = it.policy.copy(approvedWritePaths = listOf("docs/")),
            )
        }

        assertTrue(validator.validate(contract).isEmpty())
        assertEquals(listOf("docs/notes.md"), contract.requiredPaths())
    }

    @Test
    fun `unified_diff_v1 transport and patch limits validate cleanly`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    transport = TransportBlock(
                        allowed = listOf(Transport.UNIFIED_DIFF_V1, Transport.STRUCTURED_TEXT_V1),
                        preferred = Transport.UNIFIED_DIFF_V1,
                        fallbackOrder = listOf(Transport.UNIFIED_DIFF_V1, Transport.STRUCTURED_TEXT_V1),
                    ),
                    limits = LimitsBlock(
                        maxTotalBytes = 10L * 1024L * 1024L,
                        maxPatchBytes = 2L * 1024L * 1024L,
                        maxPatchFiles = 40,
                    ),
                ),
            )
        }

        assertTrue(validator.validate(contract).isEmpty())
        val parsed = BuildTaskContract.parse(contract.canonicalJson())
        assertTrue(parsed.issues.isEmpty())
        assertEquals(contract.digest(), parsed.contract!!.digest())
    }

    @Test
    fun `non-positive patch limits and unknown fallback transports are refused`() {
        val contract = ContractFixtures.valid().let {
            it.copy(
                delivery = it.delivery.copy(
                    transport = TransportBlock(
                        allowed = listOf(Transport.UNIFIED_DIFF_V1),
                        preferred = Transport.UNIFIED_DIFF_V1,
                        fallbackOrder = listOf(Transport.STRUCTURED_TEXT_V1),
                    ),
                    limits = LimitsBlock(
                        maxTotalBytes = 10L * 1024L * 1024L,
                        maxPatchBytes = 0L,
                        maxPatchFiles = -1,
                    ),
                ),
            )
        }

        val issues = validator.validate(contract)
        assertTrue(issues.any { it.field == "delivery.transport.fallback_order" })
        assertTrue(issues.any { it.field == "delivery.limits.max_patch_bytes" })
        assertTrue(issues.any { it.field == "delivery.limits.max_patch_files" })
    }

    @Test
    fun `unknown field inside delivery limits fails closed`() {
        val text = """{"contract":{"name":"build-task","version":"1.1"},"delivery":{"limits":{"unknown_cap":123}}}"""

        val outcome = BuildTaskContract.parse(text)

        assertTrue(outcome.issues.any { it.code == ContractIssueCode.UNKNOWN_SECURITY_FIELD })
    }
}
