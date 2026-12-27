package com.inscopexlabs.gitana.rorg.install

import com.inscopexlabs.gitana.rorg.install.client.GatewayBootstrapClient
import com.inscopexlabs.gitana.rorg.install.client.GatewayClientResult
import com.inscopexlabs.gitana.rorg.install.cloudflare.CloudflareDeploymentClient
import com.inscopexlabs.gitana.rorg.install.cloudflare.CloudflareResult
import com.inscopexlabs.gitana.rorg.install.cloudflare.WorkerBundleLoader
import com.inscopexlabs.gitana.rorg.install.crypto.GeneratedSecrets
import com.inscopexlabs.gitana.rorg.install.crypto.InstallationSecretsGenerator
import com.inscopexlabs.gitana.rorg.install.model.CloudflareAccountInfo
import com.inscopexlabs.gitana.rorg.install.model.GatewayRegistration
import com.inscopexlabs.gitana.rorg.install.model.GatewayStatus
import com.inscopexlabs.gitana.rorg.install.model.InstallPatProvisionOutcome
import com.inscopexlabs.gitana.rorg.install.model.InstallationAttempt
import com.inscopexlabs.gitana.rorg.install.model.InstallationConfig
import com.inscopexlabs.gitana.rorg.install.model.InstallationError
import com.inscopexlabs.gitana.rorg.install.model.InstallationErrorKind
import com.inscopexlabs.gitana.rorg.install.model.InstallationOutcome
import com.inscopexlabs.gitana.rorg.install.model.InstallationStep
import com.inscopexlabs.gitana.rorg.install.store.GatewayRegistrationStore
import com.inscopexlabs.gitana.rorg.model.CredentialKind
import com.inscopexlabs.gitana.rorg.provision.CredentialProvisioningService
import com.inscopexlabs.gitana.rorg.provision.model.ProvisioningOutcome
import com.inscopexlabs.gitana.rorg.store.CredentialStore
import java.util.UUID

/**
 * Orchestrates the 8-step idempotent RORG Gateway installation state machine
 * (`P4.3`, aligned with `P1.4` §3 and §4).
 *
 * Key hygiene invariants:
 *  - Cloudflare API tokens are read transiently from [CredentialStore].
 *  - `kek_v1` is uploaded solely as Worker Secret `RORG_KEK_V1` and zeroed in memory
 *    immediately after upload confirmation (never written to disk).
 *  - `bootstrapToken` is zeroed in memory immediately after registration completes
 *    (or on [clearSessionSecrets]), never written to disk.
 *  - Only the gateway's HMAC control key is persisted in the Keystore-backed
 *    [GatewayRegistrationStore] under an isolated alias.
 *  - Live PAT provisioning (`OPTIONAL_PAT_PROVISION`) is skipped safely in Phase 4
 *    because `RIR-006` keeps live PAT transfers blocked fail-closed until Phase 5.
 */
class InstallationOrchestrator(
    private val credentialStore: CredentialStore,
    private val registrationStore: GatewayRegistrationStore,
    private val cloudflareClient: CloudflareDeploymentClient = CloudflareDeploymentClient(),
    private val gatewayClient: GatewayBootstrapClient = GatewayBootstrapClient(),
    private val bundleLoader: WorkerBundleLoader,
    private val provisioningService: CredentialProvisioningService? = null,
    private val secretsProvider: () -> GeneratedSecrets = { InstallationSecretsGenerator.generate() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val SECRET_GATEWAY_ID = "RORG_GATEWAY_ID"
        const val SECRET_KEK_V1 = "RORG_KEK_V1"
        const val SECRET_BOOTSTRAP_TOKEN_HASH = "RORG_BOOTSTRAP_TOKEN_HASH"
        const val SECRET_EXPECTED_CF_ACCOUNT_HASH = "RORG_EXPECTED_CF_ACCOUNT_HASH"

        const val RIR_006_PAT_SKIP_REASON =
            "Skipped (public repos ready): live PAT transfer remains blocked fail-closed until RIR-006 closes in Phase 5."
    }

    // In-memory only: allows same-session retry of step 4/5 without persisting ephemeral secrets.
    private val sessionSecretsByAttempt = mutableMapOf<String, GeneratedSecrets>()

    /** Discards any in-memory ephemeral secrets (e.g. when user leaves/resets wizard). */
    fun clearSessionSecrets(attemptId: String? = null) {
        if (attemptId != null) {
            sessionSecretsByAttempt.remove(attemptId)?.clearAll()
        } else {
            sessionSecretsByAttempt.values.forEach { it.clearAll() }
            sessionSecretsByAttempt.clear()
        }
    }

    /** True if same-session bootstrap token is still in memory to retry step 5 directly. */
    fun canRetryRegistrationDirectly(attemptId: String): Boolean =
        sessionSecretsByAttempt[attemptId]?.let { !it.ephemeralCleared } == true

    /** Fetch Cloudflare accounts available to a saved Vault credential (for account picker). */
    suspend fun fetchAccounts(cloudflareCredentialId: String): AccountsFetchOutcome {
        val token = readUsableCloudflareToken(cloudflareCredentialId)
            ?: return AccountsFetchOutcome.Error(
                InstallationError(
                    kind = InstallationErrorKind.CREDENTIAL_REVOKED_OR_INVALID,
                    step = InstallationStep.CONNECT_ACCOUNT,
                    message = "Selected Cloudflare token is missing, revoked, expired, or invalid.",
                ),
            )
        return when (val res = cloudflareClient.listAccounts(token)) {
            is CloudflareResult.Failure -> AccountsFetchOutcome.Error(
                InstallationError(
                    kind = res.kind,
                    step = InstallationStep.CONNECT_ACCOUNT,
                    message = res.message,
                    httpCode = res.httpCode,
                    retryable = res.retryable,
                ),
            )
            is CloudflareResult.Success -> {
                val enriched = res.value.map { account ->
                    val sub = (cloudflareClient.getWorkersSubdomain(token, account.accountId)
                        as? CloudflareResult.Success)?.value
                    account.copy(workersSubdomain = sub)
                }
                AccountsFetchOutcome.Success(enriched)
            }
        }
    }

    /**
     * Runs (or resumes) the 8-step installation state machine.
     *
     * When [rotateBootstrapToken] is true on a resumed attempt whose secrets were already
     * uploaded, only `RORG_BOOTSTRAP_TOKEN_HASH` is rotated so `gatewayId`, `d1DatabaseId`,
     * and `RORG_KEK_V1` remain completely untouched (`P1.4` §3).
     */
    suspend fun install(
        config: InstallationConfig,
        resumeAttempt: InstallationAttempt? = null,
        rotateBootstrapToken: Boolean = false,
        allowUpdateExistingWorker: Boolean = false,
        onProgress: (InstallationStep, String) -> Unit = { _, _ -> },
    ): InstallationOutcome {
        val now = clock()
        var attempt = if (resumeAttempt != null) {
            val resourcesTouched = resumeAttempt.workerUploaded ||
                resumeAttempt.secretsUploaded ||
                resumeAttempt.registered
            // A null selection means "keep": compare against the account the attempt actually resolved.
            val accountEdited = config.selectedAccountId != null &&
                config.selectedAccountId != (resumeAttempt.config.selectedAccountId ?: resumeAttempt.accountId)
            val workerNameEdited = resumeAttempt.config.workerName != config.workerName
            val d1NameEdited = resumeAttempt.config.d1DatabaseName != config.d1DatabaseName
            if (resourcesTouched && (accountEdited || workerNameEdited || d1NameEdited)) {
                return failAttempt(
                    resumeAttempt.copy(updatedAtEpochMs = now),
                    resumeAttempt.failedStep ?: InstallationStep.CONNECT_ACCOUNT,
                    InstallationError(
                        kind = InstallationErrorKind.INVALID_CONFIG,
                        step = resumeAttempt.failedStep ?: InstallationStep.CONNECT_ACCOUNT,
                        message = "Cannot change Cloudflare account, Worker name or D1 database name after deployment started. Discard this attempt to start fresh.",
                    ),
                )
            }
            val resetCachedTargets = !resourcesTouched && (accountEdited || workerNameEdited || d1NameEdited)
            resumeAttempt.copy(
                config = config,
                failedStep = null,
                error = null,
                accountId = if (accountEdited && !resourcesTouched) null else resumeAttempt.accountId,
                workersSubdomain = if (accountEdited && !resourcesTouched) null else resumeAttempt.workersSubdomain,
                workerUrl = if (resetCachedTargets) null else resumeAttempt.workerUrl,
                d1DatabaseId = if ((accountEdited || d1NameEdited) && !resourcesTouched) null else resumeAttempt.d1DatabaseId,
                migrationApplied = if ((accountEdited || d1NameEdited) && !resourcesTouched) false else resumeAttempt.migrationApplied,
                lastCompletedStep = if (resetCachedTargets) null else resumeAttempt.lastCompletedStep,
                updatedAtEpochMs = now,
            )
        } else {
            InstallationAttempt(
                installationAttemptId = "inst_${UUID.randomUUID().toString().replace("-", "")}",
                config = config,
                startedAtEpochMs = now,
                updatedAtEpochMs = now,
            )
        }

        // Validate config before making any network calls.
        val configError = validateConfig(config)
        if (configError != null) {
            return failAttempt(attempt, InstallationStep.CONNECT_ACCOUNT, configError)
        }

        // Load Cloudflare token transiently from Phase 2 Vault.
        val cfToken = readUsableCloudflareToken(config.cloudflareCredentialId)
            ?: return failAttempt(
                attempt,
                InstallationStep.CONNECT_ACCOUNT,
                InstallationError(
                    kind = InstallationErrorKind.CREDENTIAL_REVOKED_OR_INVALID,
                    step = InstallationStep.CONNECT_ACCOUNT,
                    message = "Selected Cloudflare API token is missing, revoked, expired, or invalid.",
                ),
            )

        // --- Step 1: CONNECT_ACCOUNT ---
        onProgress(InstallationStep.CONNECT_ACCOUNT, "Connecting to Cloudflare account…")
        val accountId: String
        val workersSubdomain: String
        if (!attempt.accountId.isNullOrBlank() && !attempt.workersSubdomain.isNullOrBlank()) {
            accountId = attempt.accountId
            workersSubdomain = attempt.workersSubdomain
        } else {
            val accountsRes = cloudflareClient.listAccounts(cfToken)
            if (accountsRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.CONNECT_ACCOUNT,
                    InstallationError(accountsRes.kind, InstallationStep.CONNECT_ACCOUNT, accountsRes.message, accountsRes.httpCode, accountsRes.retryable),
                )
            }
            val accounts = (accountsRes as CloudflareResult.Success).value
            if (accounts.isEmpty()) {
                return failAttempt(
                    attempt,
                    InstallationStep.CONNECT_ACCOUNT,
                    InstallationError(
                        kind = InstallationErrorKind.PREREQUISITE_FAILED,
                        step = InstallationStep.CONNECT_ACCOUNT,
                        message = "No Cloudflare accounts are accessible with this API token.",
                    ),
                )
            }
            val selected = if (!config.selectedAccountId.isNullOrBlank()) {
                accounts.firstOrNull { it.accountId == config.selectedAccountId }
                    ?: return failAttempt(
                        attempt,
                        InstallationStep.CONNECT_ACCOUNT,
                        InstallationError(
                            kind = InstallationErrorKind.INVALID_CONFIG,
                            step = InstallationStep.CONNECT_ACCOUNT,
                            message = "Selected Cloudflare account is not accessible with this token.",
                        ),
                    )
            } else {
                accounts.first()
            }
            accountId = selected.accountId

            val subRes = cloudflareClient.getWorkersSubdomain(cfToken, accountId)
            if (subRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.CONNECT_ACCOUNT,
                    InstallationError(subRes.kind, InstallationStep.CONNECT_ACCOUNT, subRes.message, subRes.httpCode, subRes.retryable),
                )
            }
            workersSubdomain = (subRes as CloudflareResult.Success).value

            attempt = attempt.copy(
                accountId = accountId,
                workersSubdomain = workersSubdomain,
                lastCompletedStep = InstallationStep.CONNECT_ACCOUNT,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        }

        // --- Step 2: CHECK_PREREQUISITES ---
        var matchedExistingRegistration: GatewayRegistration? = null
        var isCodeOnlyRedeploy = false
        if (!hasCompleted(attempt, InstallationStep.CHECK_PREREQUISITES)) {
            onProgress(InstallationStep.CHECK_PREREQUISITES, "Checking Worker prerequisites…")
            val existsRes = cloudflareClient.workerExists(cfToken, accountId, config.workerName)
            if (existsRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.CHECK_PREREQUISITES,
                    InstallationError(existsRes.kind, InstallationStep.CHECK_PREREQUISITES, existsRes.message, existsRes.httpCode, existsRes.retryable),
                )
            }
            val exists = (existsRes as CloudflareResult.Success).value
            if (exists && !attempt.workerUploaded) {
                val localMatch = registrationStore.listRegistrations().firstOrNull {
                    it.cloudflareAccountId == accountId && it.workerName == config.workerName
                }
                if (localMatch == null) {
                    // No local registration exists — stop before touching D1 or Worker secrets!
                    return failAttempt(
                        attempt,
                        InstallationStep.CHECK_PREREQUISITES,
                        InstallationError(
                            kind = InstallationErrorKind.WORKER_NAME_TAKEN,
                            step = InstallationStep.CHECK_PREREQUISITES,
                            message = "A Worker named '${config.workerName}' already exists in this account with no matching local registration. Choose a unique Worker name, or delete the existing Worker and D1 database in the Cloudflare Dashboard before retrying.",
                        ),
                    )
                }
                if (!allowUpdateExistingWorker) {
                    return failAttempt(
                        attempt,
                        InstallationStep.CHECK_PREREQUISITES,
                        InstallationError(
                            kind = InstallationErrorKind.WORKER_NAME_TAKEN,
                            step = InstallationStep.CHECK_PREREQUISITES,
                            message = "A registered gateway named '${config.workerName}' already exists. Enable 'Update existing gateway' for a code-only redeploy (keeps secrets & D1 data intact), or choose a unique Worker name.",
                        ),
                    )
                }
                matchedExistingRegistration = localMatch
                isCodeOnlyRedeploy = true
            }
            attempt = attempt.copy(
                gatewayId = matchedExistingRegistration?.gatewayId ?: attempt.gatewayId,
                controlKeyId = matchedExistingRegistration?.controlKeyId ?: attempt.controlKeyId,
                d1DatabaseId = matchedExistingRegistration?.d1DatabaseId?.takeIf { it.isNotBlank() } ?: attempt.d1DatabaseId,
                workerUrl = matchedExistingRegistration?.baseUrl ?: attempt.workerUrl,
                secretsUploaded = if (isCodeOnlyRedeploy) true else attempt.secretsUploaded,
                registered = if (isCodeOnlyRedeploy) true else attempt.registered,
                lastCompletedStep = InstallationStep.CHECK_PREREQUISITES,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        } else if (attempt.registered) {
            // A saved registration means this attempt is a redeploy, whatever the checkbox says after a restart.
            matchedExistingRegistration = registrationStore.listRegistrations().firstOrNull {
                it.cloudflareAccountId == accountId && it.workerName == config.workerName
            }
            if (matchedExistingRegistration != null && matchedExistingRegistration.gatewayId == attempt.gatewayId) {
                isCodeOnlyRedeploy = true
            }
        }

        // --- Step 3: GENERATE_SECRETS ---
        val accountHash = InstallationSecretsGenerator.sha256Hex(accountId)
        val workerUrl = attempt.workerUrl ?: cloudflareClient.buildWorkersDevUrl(config.workerName, workersSubdomain)

        // Issue 2: If resuming after secretsUploaded && !registered (e.g. lost 201 response or app restart),
        // check if the control key was already saved before registerGateway and matches /v1/admin/identity.
        if (attempt.secretsUploaded && !attempt.registered) {
            val savedGwId = attempt.gatewayId
            val savedKeyId = attempt.controlKeyId
            if (!savedGwId.isNullOrBlank() && !savedKeyId.isNullOrBlank()) {
                val recovered = tryRecoverRegisteredIdentity(
                    workerUrl = workerUrl,
                    gatewayId = savedGwId,
                    controlKeyId = savedKeyId,
                    expectedAccountHash = accountHash,
                )
                if (recovered) {
                    sessionSecretsByAttempt.remove(attempt.installationAttemptId)?.clearAll()
                    attempt = attempt.copy(
                        registered = true,
                        lastCompletedStep = InstallationStep.REGISTER_GATEWAY,
                        updatedAtEpochMs = clock(),
                    )
                    registrationStore.saveAttempt(attempt)
                }
            }
        }

        var activeSecrets = sessionSecretsByAttempt[attempt.installationAttemptId]
        val needsBootstrapRotation = rotateBootstrapToken && attempt.secretsUploaded && !attempt.registered

        if (needsBootstrapRotation) {
            onProgress(InstallationStep.GENERATE_SECRETS, "Rotating one-time bootstrap token…")
            val rotated = secretsProvider()
            // Preserve the deployed gatewayId and RORG_KEK_V1 — only rotate bootstrap + control key material.
            val existingGatewayId = attempt.gatewayId
                ?: return failAttempt(
                    attempt,
                    InstallationStep.GENERATE_SECRETS,
                    InstallationError(InstallationErrorKind.UNEXPECTED, InstallationStep.GENERATE_SECRETS, "Missing gatewayId on resumed attempt."),
                )
            // Keep any control key already saved: the gateway may hold it even though the 201 was lost.
            val savedKeyId = attempt.controlKeyId
            val savedKey = savedKeyId?.let { registrationStore.readControlKey(existingGatewayId, it) }
            val rotatedForSameGateway = GeneratedSecrets(
                gatewayId = existingGatewayId,
                controlKeyId = if (savedKey != null) savedKeyId else rotated.controlKeyId,
                kekBytes = ByteArray(0),
                bootstrapTokenChars = rotated.bootstrapTokenChars.copyOf(),
                bootstrapTokenHash = rotated.bootstrapTokenHash,
                controlKeyBytes = savedKey ?: rotated.controlKeyBytes.copyOf(),
                registrationNonce = rotated.registrationNonce,
            ).also { it.clearKek() }
            rotated.clearAll()

            activeSecrets?.clearAll()
            activeSecrets = rotatedForSameGateway
            sessionSecretsByAttempt[attempt.installationAttemptId] = activeSecrets

            val rotateSecretRes = cloudflareClient.uploadWorkerSecret(
                apiToken = cfToken,
                accountId = accountId,
                scriptName = config.workerName,
                secretName = SECRET_BOOTSTRAP_TOKEN_HASH,
                secretValue = activeSecrets.bootstrapTokenHash,
            )
            if (rotateSecretRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(rotateSecretRes.kind, InstallationStep.DEPLOY_RESOURCES, rotateSecretRes.message, rotateSecretRes.httpCode, rotateSecretRes.retryable),
                )
            }
            attempt = attempt.copy(
                controlKeyId = activeSecrets.controlKeyId,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        } else if (activeSecrets == null && !attempt.secretsUploaded) {
            onProgress(InstallationStep.GENERATE_SECRETS, "Generating gateway keys on device…")
            val generated = secretsProvider()
            // If retrying before secretsUploaded, reuse prior gatewayId if one was recorded.
            activeSecrets = if (!attempt.gatewayId.isNullOrBlank() && attempt.gatewayId != generated.gatewayId) {
                GeneratedSecrets(
                    gatewayId = attempt.gatewayId,
                    controlKeyId = generated.controlKeyId,
                    kekBytes = generated.kekBytes.copyOf(),
                    bootstrapTokenChars = generated.bootstrapTokenChars.copyOf(),
                    bootstrapTokenHash = generated.bootstrapTokenHash,
                    controlKeyBytes = generated.controlKeyBytes.copyOf(),
                    registrationNonce = generated.registrationNonce,
                ).also { generated.clearAll() }
            } else {
                generated
            }
            sessionSecretsByAttempt[attempt.installationAttemptId] = activeSecrets
            attempt = attempt.copy(
                gatewayId = activeSecrets.gatewayId,
                controlKeyId = activeSecrets.controlKeyId,
                workerUrl = workerUrl,
                lastCompletedStep = InstallationStep.GENERATE_SECRETS,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        } else if (activeSecrets == null && attempt.secretsUploaded && !attempt.registered) {
            // App was restarted between step 4 and step 5: bootstrapToken is gone from memory by design.
            return failAttempt(
                attempt,
                InstallationStep.REGISTER_GATEWAY,
                InstallationError(
                    kind = InstallationErrorKind.REGISTRATION_REJECTED,
                    step = InstallationStep.REGISTER_GATEWAY,
                    message = "One-time bootstrap token was cleared from memory. Use 'Rotate Bootstrap & Re-register' to finish registration.",
                    retryable = true,
                ),
            )
        }

        val gatewayId = attempt.gatewayId
            ?: return failAttempt(
                attempt,
                InstallationStep.GENERATE_SECRETS,
                InstallationError(InstallationErrorKind.UNEXPECTED, InstallationStep.GENERATE_SECRETS, "Gateway ID was not initialized."),
            )
        val controlKeyId = attempt.controlKeyId
            ?: return failAttempt(
                attempt,
                InstallationStep.GENERATE_SECRETS,
                InstallationError(InstallationErrorKind.UNEXPECTED, InstallationStep.GENERATE_SECRETS, "Control key ID was not initialized."),
            )

        // --- Step 4: DEPLOY_RESOURCES ---
        if (isCodeOnlyRedeploy && !attempt.workerUploaded) {
            // Code-only redeploy for an existing registered gateway: update schema + Worker bundle only.
            // Never overwrite RORG_KEK_V1, RORG_GATEWAY_ID, RORG_BOOTSTRAP_TOKEN_HASH, or account hash!
            onProgress(InstallationStep.DEPLOY_RESOURCES, "Updating Worker bundle (preserving existing secrets & D1 data)…")
            val bundle = try {
                bundleLoader.load()
            } catch (e: Exception) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(
                        kind = InstallationErrorKind.BUNDLE_MISSING,
                        step = InstallationStep.DEPLOY_RESOURCES,
                        message = e.message ?: "Packaged RORG Worker bundle could not be loaded.",
                    ),
                )
            }
            val d1DatabaseId = attempt.d1DatabaseId?.takeIf { it.isNotBlank() } ?: run {
                val d1Res = cloudflareClient.createOrFindD1Database(cfToken, accountId, config.d1DatabaseName)
                if (d1Res is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(d1Res.kind, InstallationStep.DEPLOY_RESOURCES, d1Res.message, d1Res.httpCode, d1Res.retryable),
                    )
                }
                (d1Res as CloudflareResult.Success).value
            }
            val migRes = cloudflareClient.executeD1Migration(
                apiToken = cfToken,
                accountId = accountId,
                databaseId = d1DatabaseId,
                statements = bundle.migrationStatements(),
            )
            if (migRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(migRes.kind, InstallationStep.DEPLOY_RESOURCES, migRes.message, migRes.httpCode, migRes.retryable),
                )
            }
            val uploadRes = cloudflareClient.uploadWorkerModule(
                apiToken = cfToken,
                accountId = accountId,
                scriptName = config.workerName,
                d1DatabaseId = d1DatabaseId,
                bundle = bundle,
            )
            if (uploadRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(uploadRes.kind, InstallationStep.DEPLOY_RESOURCES, uploadRes.message, uploadRes.httpCode, uploadRes.retryable),
                )
            }
            val subEnableRes = cloudflareClient.enableWorkersDevSubdomain(cfToken, accountId, config.workerName)
            if (subEnableRes is CloudflareResult.Failure) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(subEnableRes.kind, InstallationStep.DEPLOY_RESOURCES, subEnableRes.message, subEnableRes.httpCode, subEnableRes.retryable),
                )
            }
            attempt = attempt.copy(
                d1DatabaseId = d1DatabaseId,
                migrationApplied = true,
                workerUploaded = true,
                workerUrl = workerUrl,
                lastCompletedStep = InstallationStep.DEPLOY_RESOURCES,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        } else if (!attempt.secretsUploaded) {
            onProgress(InstallationStep.DEPLOY_RESOURCES, "Provisioning D1 database and deploying Worker…")
            val bundle = try {
                bundleLoader.load()
            } catch (e: Exception) {
                return failAttempt(
                    attempt,
                    InstallationStep.DEPLOY_RESOURCES,
                    InstallationError(
                        kind = InstallationErrorKind.BUNDLE_MISSING,
                        step = InstallationStep.DEPLOY_RESOURCES,
                        message = e.message ?: "Packaged RORG Worker bundle could not be loaded.",
                    ),
                )
            }

            // 4a. D1 database (idempotent find-or-create)
            val d1DatabaseId = attempt.d1DatabaseId ?: run {
                val d1Res = cloudflareClient.createOrFindD1Database(cfToken, accountId, config.d1DatabaseName)
                if (d1Res is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(d1Res.kind, InstallationStep.DEPLOY_RESOURCES, d1Res.message, d1Res.httpCode, d1Res.retryable),
                    )
                }
                val id = (d1Res as CloudflareResult.Success).value
                attempt = attempt.copy(d1DatabaseId = id, updatedAtEpochMs = clock())
                registrationStore.saveAttempt(attempt)
                id
            }

            // 4b. D1 schema migration
            if (!attempt.migrationApplied) {
                val migRes = cloudflareClient.executeD1Migration(
                    apiToken = cfToken,
                    accountId = accountId,
                    databaseId = d1DatabaseId,
                    statements = bundle.migrationStatements(),
                )
                if (migRes is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(migRes.kind, InstallationStep.DEPLOY_RESOURCES, migRes.message, migRes.httpCode, migRes.retryable),
                    )
                }
                attempt = attempt.copy(migrationApplied = true, updatedAtEpochMs = clock())
                registrationStore.saveAttempt(attempt)
            }

            // Never take over another gateway's database: a new KEK could not read it and registration would 409.
            if (!attempt.workerUploaded) {
                val inUse = cloudflareClient.hasRegisteredGateway(cfToken, accountId, d1DatabaseId)
                if (inUse is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(inUse.kind, InstallationStep.DEPLOY_RESOURCES, inUse.message, inUse.httpCode, inUse.retryable),
                    )
                }
                if ((inUse as CloudflareResult.Success).value) {
                    return failAttempt(
                        attempt.copy(d1DatabaseId = null, migrationApplied = false),
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(
                            InstallationErrorKind.INVALID_CONFIG,
                            InstallationStep.DEPLOY_RESOURCES,
                            "D1 database '${config.d1DatabaseName}' already belongs to a gateway. Choose a different database name.",
                        ),
                    )
                }
            }

            // 4c. Upload Worker ES-module bundle with RORG_DB binding
            if (!attempt.workerUploaded) {
                val uploadRes = cloudflareClient.uploadWorkerModule(
                    apiToken = cfToken,
                    accountId = accountId,
                    scriptName = config.workerName,
                    d1DatabaseId = d1DatabaseId,
                    bundle = bundle,
                )
                if (uploadRes is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(uploadRes.kind, InstallationStep.DEPLOY_RESOURCES, uploadRes.message, uploadRes.httpCode, uploadRes.retryable),
                    )
                }
                val subEnableRes = cloudflareClient.enableWorkersDevSubdomain(cfToken, accountId, config.workerName)
                if (subEnableRes is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(subEnableRes.kind, InstallationStep.DEPLOY_RESOURCES, subEnableRes.message, subEnableRes.httpCode, subEnableRes.retryable),
                    )
                }
                attempt = attempt.copy(workerUploaded = true, workerUrl = workerUrl, updatedAtEpochMs = clock())
                registrationStore.saveAttempt(attempt)
            }

            // 4d. Upload Worker Secrets (KEK is zeroed immediately once upload succeeds!)
            val secrets = checkNotNull(activeSecrets) { "Missing in-memory secrets before secret upload." }
            val secretPairs = listOf(
                SECRET_GATEWAY_ID to secrets.gatewayId,
                SECRET_KEK_V1 to secrets.kekBase64Url(),
                SECRET_BOOTSTRAP_TOKEN_HASH to secrets.bootstrapTokenHash,
                SECRET_EXPECTED_CF_ACCOUNT_HASH to accountHash,
            )
            for ((name, value) in secretPairs) {
                val secRes = cloudflareClient.uploadWorkerSecret(
                    apiToken = cfToken,
                    accountId = accountId,
                    scriptName = config.workerName,
                    secretName = name,
                    secretValue = value,
                )
                if (secRes is CloudflareResult.Failure) {
                    return failAttempt(
                        attempt,
                        InstallationStep.DEPLOY_RESOURCES,
                        InstallationError(secRes.kind, InstallationStep.DEPLOY_RESOURCES, secRes.message, secRes.httpCode, secRes.retryable),
                    )
                }
            }
            // All Worker Secrets uploaded — zero KEK immediately before starting step 5.
            secrets.clearKek()

            attempt = attempt.copy(
                secretsUploaded = true,
                lastCompletedStep = InstallationStep.DEPLOY_RESOURCES,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        }

        // --- Step 5: REGISTER_GATEWAY ---
        if (!attempt.registered) {
            onProgress(InstallationStep.REGISTER_GATEWAY, "Completing authenticated gateway handshake…")
            val secrets = checkNotNull(activeSecrets) { "Missing in-memory secrets before registration." }
            // Issue 2: Persist control HMAC key BEFORE registerGateway so a lost 201 response can recover via /v1/admin/identity.
            registrationStore.saveControlKey(gatewayId, controlKeyId, secrets.controlKeyBytes)
            val regRes = gatewayClient.registerGateway(
                baseUrl = workerUrl,
                gatewayId = gatewayId,
                controlKeyId = controlKeyId,
                controlKeyBytes = secrets.controlKeyBytes,
                bootstrapToken = secrets.bootstrapTokenString(),
                clientLabel = config.clientLabel,
                registrationNonce = secrets.registrationNonce,
            )
            if (regRes is GatewayClientResult.Failure) {
                val shouldProbeRecovery = regRes.kind == InstallationErrorKind.NETWORK_ERROR || regRes.httpCode == 409
                val recovered = shouldProbeRecovery && tryRecoverRegisteredIdentity(
                    workerUrl = workerUrl,
                    gatewayId = gatewayId,
                    controlKeyId = controlKeyId,
                    expectedAccountHash = accountHash,
                )
                if (!recovered) {
                    return failAttempt(
                        attempt,
                        InstallationStep.REGISTER_GATEWAY,
                        InstallationError(regRes.kind, InstallationStep.REGISTER_GATEWAY, regRes.message, regRes.httpCode, regRes.retryable),
                    )
                }
            }

            // Registration confirmed — wipe all in-memory secrets immediately.
            secrets.clearAll()
            sessionSecretsByAttempt.remove(attempt.installationAttemptId)

            attempt = attempt.copy(
                registered = true,
                lastCompletedStep = InstallationStep.REGISTER_GATEWAY,
                updatedAtEpochMs = clock(),
            )
            registrationStore.saveAttempt(attempt)
        }

        // --- Step 6: VERIFY_INSTALLATION ---
        onProgress(InstallationStep.VERIFY_INSTALLATION, "Verifying gateway health and ownership…")
        val healthRes = gatewayClient.checkHealth(workerUrl)
        if (healthRes is GatewayClientResult.Failure) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(healthRes.kind, InstallationStep.VERIFY_INSTALLATION, healthRes.message, healthRes.httpCode, healthRes.retryable),
            )
        }
        val health = (healthRes as GatewayClientResult.Success).value
        if (health.snapshotsSupported) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Gateway unexpectedly reported snapshotsSupported=true (violates v1 contract).",
                ),
            )
        }

        val storedControlKey = registrationStore.readControlKey(gatewayId, controlKeyId)
            ?: return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Stored gateway control key is missing from Android Keystore.",
                ),
            )
        val identityRes = try {
            gatewayClient.verifyIdentity(workerUrl, controlKeyId, storedControlKey)
        } finally {
            storedControlKey.fill(0)
        }
        if (identityRes is GatewayClientResult.Failure) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(identityRes.kind, InstallationStep.VERIFY_INSTALLATION, identityRes.message, identityRes.httpCode, identityRes.retryable),
            )
        }
        val identity = (identityRes as GatewayClientResult.Success).value
        if (!InstallationSecretsGenerator.constantTimeEquals(identity.gatewayId, gatewayId)) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Gateway identity mismatch: returned gatewayId did not match deployed secret.",
                ),
            )
        }
        if (identity.cloudflareAccountHash == null ||
            !InstallationSecretsGenerator.constantTimeEquals(identity.cloudflareAccountHash, accountHash)
        ) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Gateway ownership check failed: cloudflareAccountHash mismatch.",
                ),
            )
        }
        if (identity.snapshotsSupported || !identity.readOnly) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Gateway capabilities did not match v1 read-only contract.",
                ),
            )
        }

        // Issue 12: Verify Cloudflare deployment metadata (P1.4 §4.2) alongside health & signed identity.
        val metaRes = cloudflareClient.getWorkerDeploymentMetadata(
            apiToken = cfToken,
            accountId = accountId,
            scriptName = config.workerName,
            expectedWorkersSubdomain = workersSubdomain,
        )
        if (metaRes is CloudflareResult.Failure) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = metaRes.kind,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = metaRes.message,
                    httpCode = metaRes.httpCode,
                    retryable = metaRes.retryable,
                ),
            )
        }
        val deployMeta = (metaRes as CloudflareResult.Success).value
        if (!deployMeta.workersDevEnabled || !deployMeta.hasD1Binding) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Cloudflare Worker deployment metadata failed verification (missing D1 binding or disabled workers.dev route).",
                ),
            )
        }
        val expectedD1Id = attempt.d1DatabaseId?.takeIf { it.isNotBlank() }
        if (expectedD1Id != null && deployMeta.d1DatabaseId != null && deployMeta.d1DatabaseId != expectedD1Id) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Deployed Worker RORG_DB binding does not match expected D1 database ID.",
                ),
            )
        }
        if (deployMeta.expectedWorkersDevUrl != null && deployMeta.expectedWorkersDevUrl != workerUrl) {
            return failAttempt(
                attempt,
                InstallationStep.VERIFY_INSTALLATION,
                InstallationError(
                    kind = InstallationErrorKind.OWNERSHIP_MISMATCH,
                    step = InstallationStep.VERIFY_INSTALLATION,
                    message = "Deployed Worker hostname does not match expected workers.dev origin.",
                ),
            )
        }

        // Persist verified gateway registration before optional Step 7 so CredentialProvisioningService
        // can inspect the REGISTERED, ownership-verified gateway record.
        val verifiedAt = clock()
        val existingReg = matchedExistingRegistration
            ?: registrationStore.getRegistration(gatewayId)
        val initialRegistration = GatewayRegistration(
            gatewayId = gatewayId,
            displayName = config.displayName.trim().ifEmpty { config.workerName },
            baseUrl = workerUrl,
            hostingProvider = InstallationConfig.HOSTING_PROVIDER_CLOUDFLARE,
            cloudflareAccountId = accountId,
            cloudflareAccountHash = accountHash,
            cloudflareCredentialId = config.cloudflareCredentialId,
            workerName = config.workerName,
            d1DatabaseId = attempt.d1DatabaseId ?: existingReg?.d1DatabaseId.orEmpty(),
            d1DatabaseName = config.d1DatabaseName,
            controlKeyId = controlKeyId,
            gatewayVersion = identity.apiVersion,
            status = GatewayStatus.REGISTERED,
            ownershipVerified = true,
            snapshotsSupported = false,
            provisionedCredentials = existingReg?.provisionedCredentials ?: emptyList(),
            registeredAtEpochMs = existingReg?.registeredAtEpochMs ?: verifiedAt,
            lastVerifiedAtEpochMs = verifiedAt,
        )
        registrationStore.saveRegistration(initialRegistration)

        // --- Step 7: OPTIONAL_PAT_PROVISION (Issue 4) ---
        val patOutcomes = mutableListOf<InstallPatProvisionOutcome>()
        val selectedPatIds = config.selectedPatCredentialIds.distinct()
        val patSummary = if (selectedPatIds.isEmpty()) {
            onProgress(InstallationStep.OPTIONAL_PAT_PROVISION, "Skipping live PAT transfer (RIR-006)…")
            RIR_006_PAT_SKIP_REASON
        } else if (provisioningService == null) {
            onProgress(InstallationStep.OPTIONAL_PAT_PROVISION, "PAT provisioning service unavailable; skipping…")
            "Selected PATs were skipped because provisioning is unavailable in this session ($RIR_006_PAT_SKIP_REASON)."
        } else {
            onProgress(InstallationStep.OPTIONAL_PAT_PROVISION, "Provisioning ${selectedPatIds.size} selected PAT(s)…")
            for (patId in selectedPatIds) {
                val confirmedRepo = config.confirmedPatRepos[patId].orEmpty()
                val outcome = provisioningService.provisionCredential(
                    gatewayId = gatewayId,
                    credentialId = patId,
                    confirmedCanonicalRepoId = confirmedRepo,
                )
                val entry = when (outcome) {
                    is ProvisioningOutcome.Succeeded -> InstallPatProvisionOutcome(
                        credentialId = patId,
                        status = "PROVISIONED",
                        message = "Provisioned to gateway.",
                    )
                    is ProvisioningOutcome.Blocked -> InstallPatProvisionOutcome(
                        credentialId = patId,
                        status = "BLOCKED_RIR006",
                        message = outcome.error.message,
                    )
                    is ProvisioningOutcome.PendingOfflineSync -> InstallPatProvisionOutcome(
                        credentialId = patId,
                        status = "PENDING_SYNC",
                        message = outcome.error.message,
                    )
                    is ProvisioningOutcome.Failed -> InstallPatProvisionOutcome(
                        credentialId = patId,
                        status = "FAILED",
                        message = outcome.error.message,
                    )
                }
                patOutcomes += entry
            }
            val okCount = patOutcomes.count { it.status == "PROVISIONED" }
            val blockedCount = patOutcomes.count { it.status == "BLOCKED_RIR006" }
            val failedCount = patOutcomes.count { it.status == "FAILED" || it.status == "PENDING_SYNC" }
            "PAT provisioning summary: $okCount provisioned, $blockedCount blocked (RIR-006 fail-closed), $failedCount failed."
        }
        attempt = attempt.copy(
            lastCompletedStep = InstallationStep.OPTIONAL_PAT_PROVISION,
            patProvisionSkippedReason = patSummary,
            updatedAtEpochMs = clock(),
        )
        registrationStore.saveAttempt(attempt)

        // --- Step 8: COMPLETE ---
        onProgress(InstallationStep.COMPLETE, "Saving gateway registration…")
        val finalRegistration = registrationStore.getRegistration(gatewayId) ?: initialRegistration
        registrationStore.deleteAttempt(attempt.installationAttemptId)

        return InstallationOutcome.Succeeded(
            registration = finalRegistration,
            attemptId = attempt.installationAttemptId,
            patProvisionSkippedReason = patSummary,
            patProvisionOutcomes = patOutcomes,
            codeOnlyRedeploy = isCodeOnlyRedeploy,
        )
    }

    private suspend fun tryRecoverRegisteredIdentity(
        workerUrl: String,
        gatewayId: String,
        controlKeyId: String,
        expectedAccountHash: String,
    ): Boolean {
        val savedKey = registrationStore.readControlKey(gatewayId, controlKeyId) ?: return false
        val identityRes = try {
            gatewayClient.verifyIdentity(workerUrl, controlKeyId, savedKey)
        } finally {
            savedKey.fill(0)
        }
        if (identityRes !is GatewayClientResult.Success) return false
        val id = identityRes.value
        return InstallationSecretsGenerator.constantTimeEquals(id.gatewayId, gatewayId) &&
            InstallationSecretsGenerator.constantTimeEquals(id.controlKeyId, controlKeyId) &&
            id.cloudflareAccountHash != null &&
            InstallationSecretsGenerator.constantTimeEquals(id.cloudflareAccountHash, expectedAccountHash) &&
            id.readOnly &&
            !id.snapshotsSupported
    }

    /** Re-verify an already registered gateway's health and signed identity. */
    suspend fun verifyRegisteredGateway(gatewayId: String): GatewayRegistration? {
        val existing = registrationStore.getRegistration(gatewayId) ?: return null
        val health = gatewayClient.checkHealth(existing.baseUrl)
        if (health !is GatewayClientResult.Success) {
            return existing.copy(status = GatewayStatus.UNREACHABLE).also {
                registrationStore.saveRegistration(it)
            }
        }
        val controlKey = registrationStore.readControlKey(existing.gatewayId, existing.controlKeyId)
            ?: return existing.copy(status = GatewayStatus.ERROR).also {
                registrationStore.saveRegistration(it)
            }
        val identity = try {
            gatewayClient.verifyIdentity(existing.baseUrl, existing.controlKeyId, controlKey)
        } finally {
            controlKey.fill(0)
        }
        val updated = when (identity) {
            is GatewayClientResult.Success -> {
                val verified = InstallationSecretsGenerator.constantTimeEquals(identity.value.gatewayId, existing.gatewayId) &&
                    identity.value.cloudflareAccountHash != null &&
                    InstallationSecretsGenerator.constantTimeEquals(identity.value.cloudflareAccountHash, existing.cloudflareAccountHash) &&
                    !identity.value.snapshotsSupported
                existing.copy(
                    status = if (verified) GatewayStatus.REGISTERED else GatewayStatus.ERROR,
                    ownershipVerified = verified,
                    gatewayVersion = identity.value.apiVersion,
                    lastVerifiedAtEpochMs = clock(),
                )
            }
            is GatewayClientResult.Failure -> existing.copy(
                status = if (identity.kind == InstallationErrorKind.NETWORK_ERROR) {
                    GatewayStatus.UNREACHABLE
                } else {
                    GatewayStatus.ERROR
                },
            )
        }
        return registrationStore.saveRegistration(updated)
    }

    private suspend fun readUsableCloudflareToken(credentialId: String): String? {
        val meta = credentialStore.getMetadata(credentialId) ?: return null
        if (meta.kind != CredentialKind.CLOUDFLARE_API_TOKEN) return null
        if (!meta.isUsable(clock())) return null
        return credentialStore.readSecret(credentialId)?.takeIf { it.isNotBlank() }
    }

    private fun validateConfig(config: InstallationConfig): InstallationError? {
        if (config.cloudflareCredentialId.isBlank()) {
            return InstallationError(
                InstallationErrorKind.CREDENTIAL_MISSING,
                InstallationStep.CONNECT_ACCOUNT,
                "Select a saved Cloudflare API token.",
            )
        }
        if (!InstallationConfig.isValidWorkerName(config.workerName)) {
            return InstallationError(
                InstallationErrorKind.INVALID_CONFIG,
                InstallationStep.CONNECT_ACCOUNT,
                "Worker name must be 1–63 lowercase letters, digits, or hyphens.",
            )
        }
        if (!InstallationConfig.isValidD1Name(config.d1DatabaseName)) {
            return InstallationError(
                InstallationErrorKind.INVALID_CONFIG,
                InstallationStep.CONNECT_ACCOUNT,
                "D1 database name must be 1–63 lowercase letters, digits, or hyphens.",
            )
        }
        if (config.displayName.trim().length > 64) {
            return InstallationError(
                InstallationErrorKind.INVALID_CONFIG,
                InstallationStep.CONNECT_ACCOUNT,
                "Display name must be 64 characters or fewer.",
            )
        }
        return null
    }

    private fun hasCompleted(attempt: InstallationAttempt, step: InstallationStep): Boolean {
        val last = attempt.lastCompletedStep ?: return false
        return last.order >= step.order
    }

    private suspend fun failAttempt(
        attempt: InstallationAttempt,
        step: InstallationStep,
        error: InstallationError,
    ): InstallationOutcome.Failed {
        val updated = attempt.copy(
            failedStep = step,
            error = error,
            updatedAtEpochMs = clock(),
        )
        registrationStore.saveAttempt(updated)
        return InstallationOutcome.Failed(updated, error)
    }

    sealed class AccountsFetchOutcome {
        data class Success(val accounts: List<CloudflareAccountInfo>) : AccountsFetchOutcome()
        data class Error(val error: InstallationError) : AccountsFetchOutcome()
    }
}
