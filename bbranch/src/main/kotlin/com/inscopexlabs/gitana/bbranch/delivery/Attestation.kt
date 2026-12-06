package com.inscopexlabs.gitana.bbranch.delivery

/**
 * The attestation of a delivery.
 *
 * The attestation travels with the commit, in the trailers of the commit message. It says
 * how the files arrived, so that the history of the branch answers the question without
 * a guess (addendum, stage 5).
 *
 * The trailers never carry a secret: the token of the operator is not part of them, and
 * neither is the content of a file.
 *
 * @property transport the transport the delivery arrived through.
 * @property agentId the identity of the agent, as the envelope declared it. It is
 * unverified: an agent report is not a fact (decision D2).
 * @property envelopeDigest the digest of the answer of the agent.
 * @property contractDigest the digest of the frozen contract.
 * @property uploadedBy the identity of the operator, as the token of the operator sees it.
 * @property capabilityReason why the delivery was expected in this way.
 */
data class Attestation(
    val transport: String,
    val agentId: String,
    val envelopeDigest: String,
    val contractDigest: String,
    val uploadedBy: String,
    val capabilityReason: String,
) {
    /** The trailers of the commit message. */
    fun trailers(): List<String> = listOf(
        "delivery-transport: " + transport,
        "agent-id: " + agentId,
        "envelope-digest: " + envelopeDigest,
        "contract-digest: " + contractDigest,
        "uploaded-by: " + uploadedBy,
        "capability-reason: " + capabilityReason,
    )

    /** The commit message with the trailers. */
    fun commitMessage(summary: String): String =
        (listOf(summary, "") + trailers()).joinToString("\n")
}
