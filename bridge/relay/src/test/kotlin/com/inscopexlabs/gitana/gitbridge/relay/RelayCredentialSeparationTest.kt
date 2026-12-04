/**
 * E3 — Credential class separation.
 *
 * Proves the relay client uses ONLY relay-device credentials and rejects
 * GitHub PATs, local-client bearers, missing/invalid/unreadable credentials,
 * and credentials embedded in URLs, while RelaySessionCredentialIssuer issues
 * only relay-scoped capability URLs.
 */
package com.inscopexlabs.gitana.gitbridge.relay

import com.inscopexlabs.gitana.gitbridge.contracts.error.ErrorCode
import com.inscopexlabs.gitana.gitbridge.core.ports.CredentialIssue
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayCredentialSeparationTest {

    @Test
    fun `relay client accepts relay-device credential`() = runTest {
        val clock = TestRelayClock()
        val credentialSource = TestCredentialSource()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(
            harness = harness,
            credentialSource = credentialSource,
            clock = clock,
        )

        val result = client.connect()
        assertTrue("Expected Connected, got $result", result is RelayConnectResult.Connected)
        assertEquals(1, harness.upgrades.size)
        assertEquals(
            "Bearer ${TestCredentialSource.defaultCredentialBase64()}",
            harness.upgrades.single().authorizationHeader,
        )
        // Plaintext CharArray returned from source must be zeroized immediately.
        assertTrue(credentialSource.issuedBuffers.single().all { it == '\u0000' })
    }

    @Test
    fun `relay client refuses a GitHub PAT substituted for relay credential pre-network`() = runTest {
        val pats = listOf(
            "ghp_1234567890abcdef1234567890abcdef1234",
            "github_pat_11AAAAAA00000000000000_abcdefghijklmnopqrstuvwxyz0123456789",
        )
        pats.forEach { pat ->
            val spyNet = SpyNetworkEnvironment()
            val harness = MockRelayHarness()
            val source = TestCredentialSource(credentialText = pat)
            val client = newClientUnderTest(
                harness = harness,
                credentialSource = source,
                httpClient = spyNet.newOkHttpClient(),
            )

            val result = client.connect()
            assertTrue("Expected Failed for PAT, got $result", result is RelayConnectResult.Failed)
            val failure = (result as RelayConnectResult.Failed).failure
            assertEquals(RelayFailure.CredentialInvalid, failure)
            assertEquals(0, harness.openerCalls.get())
            assertEquals(0, spyNet.dnsQueries.size)
            assertEquals(0, spyNet.socketAttempts.get())
            assertNoSecretLeaks(failure.toString() + "|" + failure.error.message, listOf(pat))
        }
    }

    @Test
    fun `relay client refuses a local-client bearer or unauthorized credential class`() = runTest {
        // Non-32-byte local bearer token is rejected pre-network.
        val shortLocalToken = "local_bearer_short_token"
        val spyNet = SpyNetworkEnvironment()
        val harness = MockRelayHarness()
        val shortClient = newClientUnderTest(
            harness = harness,
            credentialSource = TestCredentialSource(credentialText = shortLocalToken),
            httpClient = spyNet.newOkHttpClient(),
        )
        val preNetwork = shortClient.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.CredentialInvalid, preNetwork.failure)
        assertEquals(0, harness.openerCalls.get())

        // Even a syntactically valid 32-byte credential from the LOCAL_CLIENT class is rejected
        // by the relay at upgrade (401) and cannot fall back to another credential source.
        val localClassSecret = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { 0x5A })
        val rejectingHarness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.failFromServer(IOException("Unauthorized"), httpStatusCode = 401)
            },
        )
        val localClientAttempt = newClientUnderTest(
            harness = rejectingHarness,
            credentialSource = TestCredentialSource(credentialText = localClassSecret),
        )
        val failedUpgrade = localClientAttempt.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.UpgradeRejected(401), failedUpgrade.failure)
        assertEquals(ErrorCode.AUTH_FAILED, failedUpgrade.failure.error.code)
        assertNoSecretLeaks(
            failedUpgrade.failure.toString() + "|" + failedUpgrade.failure.error.message,
            listOf(localClassSecret, shortLocalToken),
        )
    }

    @Test
    fun `missing relay-device credential prevents connection before any network call`() = runTest {
        listOf<String?>(null, "").forEach { missingValue ->
            val spyNet = SpyNetworkEnvironment()
            val harness = MockRelayHarness()
            val client = newClientUnderTest(
                harness = harness,
                credentialSource = TestCredentialSource(credentialText = missingValue),
                httpClient = spyNet.newOkHttpClient(),
            )

            val result = client.connect()
            assertTrue(result is RelayConnectResult.Failed)
            val failure = (result as RelayConnectResult.Failed).failure
            assertEquals(RelayFailure.CredentialMissing, failure)
            assertEquals(ErrorCode.AUTH_FAILED, failure.error.code)
            assertEquals(0, harness.openerCalls.get())
            assertEquals(0, spyNet.dnsQueries.size)
            assertEquals(0, spyNet.socketAttempts.get())
        }
    }

    @Test
    fun `invalid relay-device credential prevents connection`() = runTest {
        // Malformed base64url is rejected pre-network.
        val spyNet = SpyNetworkEnvironment()
        val malformedClient = newClientUnderTest(
            harness = MockRelayHarness(),
            credentialSource = TestCredentialSource(credentialText = "not valid base64!@#"),
            httpClient = spyNet.newOkHttpClient(),
        )
        val malformedResult = malformedClient.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.CredentialInvalid, malformedResult.failure)
        assertEquals(0, spyNet.socketAttempts.get())

        // Unrecognized 32-byte credential fails closed with 401 at upgrade.
        val unrecognized = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 0x7E })
        val harness = MockRelayHarness(
            onUpgrade = { upgrade, _ ->
                upgrade.socket.failFromServer(IOException("Unauthorized"), httpStatusCode = 401)
            },
        )
        val rejectedClient = newClientUnderTest(
            harness = harness,
            credentialSource = TestCredentialSource(credentialText = unrecognized),
        )
        val rejected = rejectedClient.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.UpgradeRejected(401), rejected.failure)
        assertNoSecretLeaks(rejected.failure.error.message, listOf(unrecognized))
    }

    @Test
    fun `unreadable or revoked relay-device credential prevents connection pre-network`() = runTest {
        val spyNet = SpyNetworkEnvironment()
        val harness = MockRelayHarness()
        val unavailableClient = newClientUnderTest(
            harness = harness,
            credentialSource = TestCredentialSource(
                throwOnRead = IllegalStateException("Vault key unavailable for secret_abc"),
            ),
            httpClient = spyNet.newOkHttpClient(),
        )
        val unavailable = unavailableClient.connect() as RelayConnectResult.Failed
        assertEquals(RelayFailure.CredentialUnavailable, unavailable.failure)
        assertEquals(0, harness.openerCalls.get())
        assertEquals(0, spyNet.dnsQueries.size)
        assertEquals(0, spyNet.socketAttempts.get())
        assertNoSecretLeaks(unavailable.failure.error.message, listOf("secret_abc"))
    }

    @Test
    fun `wrong-class 32-byte credential cannot verify session_hello even if upgrade proceeds`() = runTest {
        val clock = TestRelayClock()
        val wrongKeyCredential = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32) { 0x42 })
        // Harness signs session_hello using the real RELAY_DEVICE key, while client holds a different 32B secret.
        val harness = MockRelayHarness(
            clock = clock,
            credentialBytes = TestCredentialSource.defaultCredentialBytes(),
        )
        val client = newClientUnderTest(
            harness = harness,
            credentialSource = TestCredentialSource(credentialText = wrongKeyCredential),
            clock = clock,
        )

        val result = client.connect()
        assertTrue("Expected Failed, got $result", result is RelayConnectResult.Failed)
        val failure = (result as RelayConnectResult.Failed).failure
        assertTrue("Expected MalformedMac, got $failure", failure is RelayFailure.MalformedMac)
        assertEquals(RelayClient.CLOSE_UNAUTHORIZED, harness.upgrades.single().socket.closeCodes.first())
        assertNoSecretLeaks(failure.toString() + "|" + failure.error.message, listOf(wrongKeyCredential))
    }

    @Test
    fun `relay session credential issuer issues only relay-scope credentials`() = runTest {
        val clock = TestRelayClock(initialMillis = 1_700_000_000_000L)
        val deviceCredential = TestCredentialSource.defaultCredentialBase64()
        val harness = MockRelayHarness(clock = clock)
        val client = newClientUnderTest(
            harness = harness,
            credentialSource = TestCredentialSource(credentialText = deviceCredential),
            clock = clock,
        )
        assertTrue(client.connect() is RelayConnectResult.Connected)

        val issuer = RelaySessionCredentialIssuer(
            configProvider = { fakeRelayConfig() },
            clock = clock,
            register = { lifetime -> client.registerCapability(lifetime) },
        )

        val sessionExpiry = clock.nowMillis() + 3_600_000L
        val issueResult = issuer.issue(sessionExpiry)
        assertTrue("Expected Issued, got $issueResult", issueResult is CredentialIssue.Issued)
        val issued = (issueResult as CredentialIssue.Issued).credential

        assertTrue(issued.secret.startsWith("cap_"))
        assertEquals(
            "https://relay.example.invalid/gitana/nav/v1/s?t=${issued.secret}",
            issued.handover,
        )
        // Capability lifetime is capped at 10 minutes even if session lasts 1 hour.
        assertEquals(clock.nowMillis() + RelayClient.DEFAULT_CAPABILITY_LIFETIME_MILLIS, issued.expiresAtMillis)
        // Device credential and GitHub PAT never appear in issued secret or handover URL.
        assertNoSecretLeaks(issued.secret + "|" + issued.handover, listOf(deviceCredential, "ghp_", "bearer"))

        // Refuses when disabled or expired without registering a capability.
        val disabledIssuer = RelaySessionCredentialIssuer(
            config = fakeRelayConfig(enabled = false),
            clock = clock,
            register = { throw AssertionError("register must not be called when disabled") },
        )
        assertTrue(disabledIssuer.issue(sessionExpiry) is CredentialIssue.Failed)
        assertTrue(issuer.issue(clock.nowMillis() - 1L) is CredentialIssue.Failed)
    }

    @Test
    fun `privacy - config validation rejects credentials in URL and toString exposes no secrets`() {
        val secret = "super_secret_token_999"
        val userInfoConfig = fakeRelayConfig(connectUrl = "wss://user:$secret@relay.example.invalid/connect")
        val queryConfig = fakeRelayConfig(connectUrl = "wss://relay.example.invalid/connect?token=$secret")
        val validConfig = fakeRelayConfig()

        val userInfoValidation = userInfoConfig.validate()
        val queryValidation = queryConfig.validate()
        assertTrue(userInfoValidation is RelayConfigValidation.Invalid)
        assertTrue(queryValidation is RelayConfigValidation.Invalid)

        assertNoSecretLeaks(
            userInfoValidation.toString() + "|" + queryValidation.toString(),
            listOf(secret),
        )
        // RelayConfig intentionally stores no credential property at all.
        assertFalse(validConfig.toString().contains(TestCredentialSource.defaultCredentialBase64()))
        assertNull(java.net.URI(validConfig.connectUrl).userInfo)
    }

    @Test
    fun `privacy - credential failure surfaces contain no credential value`() = runTest {
        val secret = TestCredentialSource.defaultCredentialBase64()
        val patSecret = "ghp_sensitiveTokenValue1234567890"
        val failures = listOf(
            RelayFailure.CredentialMissing,
            RelayFailure.CredentialUnavailable,
            RelayFailure.CredentialInvalid,
            RelayFailure.UpgradeRejected(401),
            RelayFailure.AuthenticationFailed,
        )
        failures.forEach { failure ->
            assertNoSecretLeaks(
                failure.toString() + "|" + failure.error.toString() + "|" + failure.error.message,
                listOf(secret, patSecret),
            )
        }
    }
}
