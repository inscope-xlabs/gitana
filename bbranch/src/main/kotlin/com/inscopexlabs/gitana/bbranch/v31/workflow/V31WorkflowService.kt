package com.inscopexlabs.gitana.bbranch.v31.workflow

import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.contract.JsonValue
import com.inscopexlabs.gitana.bbranch.contract.jsonObject
import com.inscopexlabs.gitana.bbranch.contract.obj
import com.inscopexlabs.gitana.bbranch.contract.sha256Hex
import com.inscopexlabs.gitana.bbranch.contract.string
import com.inscopexlabs.gitana.bbranch.delivery.patch.ParsedPatch
import com.inscopexlabs.gitana.bbranch.delivery.patch.PatchParseResult
import com.inscopexlabs.gitana.bbranch.delivery.patch.UnifiedDiffParser
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.v31.V31
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorAdministration
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorRole
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.inscopexlabs.gitana.bbranch.v31.contract.Btc12Contract
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptanceCheckRunner
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptedTransferInput
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryInput
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryManager
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryStatus
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthority
import com.inscopexlabs.gitana.bbranch.v31.delivery.SecretScanStatus
import com.inscopexlabs.gitana.bbranch.v31.dossier.ContextManifest
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierBuilder
import com.inscopexlabs.gitana.bbranch.v31.dossier.DossierTree
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeGate
import com.inscopexlabs.gitana.bbranch.v31.freeze.FreezeInput
import com.inscopexlabs.gitana.bbranch.v31.github.GitHubTreeReader
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.ValidationRecord
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGate
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseGateInput
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIssuance
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseLifecycle
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseState
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmission
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseSubmissionRegistry
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseWritePolicy
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencyGraph
import com.inscopexlabs.gitana.bbranch.v31.transfer.DependencySnapshot
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffAuthority
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferExecutor
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferInput
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferStatus
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The scanner that decides whether a set of files holds a secret.
 *
 * No scanner ships with the module. The workflow fails closed without one: a missing scanner
 * is reported as [SecretScanStatus.UNAVAILABLE], which the gates refuse.
 */
fun interface V31SecretScan {

    /** Scans the files and reports what the scan found. */
    fun scan(files: Map<String, ByteArray>): SecretScanStatus
}

/**
 * The implementation of [V31Workflow] on the trusted services of the module.
 *
 * The service holds no state of its own. Every fact it needs is read from the trusted record
 * store or from the provider, and every action that changes a fact goes through a gate that
 * records its own decision. The service adds three things: it orders the steps, it refuses a
 * step that the lifecycle of the response does not allow, and it assembles the inputs of the
 * gates from the commits that the provider holds, never from a value that a caller supplied.
 *
 * @param gitHub the provider port.
 * @param store the trusted record store.
 * @param dossierProvisioner writes the dossier onto the task branch.
 * @param responseBranchProvisioner cuts the response branch.
 * @param responseIntake writes the response of an agent onto its branch.
 * @param signOffAuthority records the sign-off of an operator, or null when no operator is configured.
 * @param rebuildAuthority records the rebuild authorization of an operator, or null.
 * @param transferExecutor moves accepted work into the task branch, or null without its adapters.
 * @param deliveryManager builds the delivery and opens the pull request, or null without its adapters.
 * @param secretScan the secret scanner, or null; without one the gates that need it refuse.
 * @param acceptanceRunner runs the acceptance checks of the delivery, or null; without one delivery refuses.
 * @param credentialLifetime how long the credential of a response lives.
 * @param clock the clock of the workflow.
 * @param operatorVerifier verifies the token of an operator that is added; null refuses the grant.
 * @param operatorAdministration the writable side of the directory; null refuses the grant.
 * @param ids the source of random lowercase hexadecimal text, at least 24 characters long.
 */
class V31WorkflowService(
    private val gitHub: BBranchGitHubPort,
    private val store: TrustedRecordStore,
    private val dossierProvisioner: DossierProvisioner,
    private val responseBranchProvisioner: ResponseBranchProvisioner,
    private val responseIntake: ResponseIntake,
    private val signOffAuthority: SignOffAuthority?,
    private val rebuildAuthority: RebuildAuthority?,
    private val transferExecutor: TransferExecutor?,
    private val deliveryManager: DeliveryManager?,
    private val secretScan: V31SecretScan? = null,
    private val operatorVerifier: OperatorIdentityVerifier? = null,
    private val operatorAdministration: OperatorAdministration? = null,
    private val acceptanceRunner: AcceptanceCheckRunner? = null,
    private val credentialLifetime: Duration = Duration.ofHours(2),
    private val clock: () -> Instant = { Instant.now() },
    private val ids: () -> String = { UUID.randomUUID().toString().replace("-", "") },
    private val transitionBoundary: TaskTransitionBoundary? = null,
) : V31Workflow {

    private val ledger = V31Ledger(store)
    private val registry = ResponseSubmissionRegistry(store)
    private val treeReader = GitHubTreeReader(gitHub)
    private val transitionAdapter = transitionBoundary?.let(::V31TransitionAdapter)

    /**
     * Serializes actions per task (`CNC-1`, `CNC-2`). Distinct tasks — including tasks on the
     * same repository (`CNC-5`) — execute concurrently without sharing a global mutex.
     */
    private val taskMutexes = ConcurrentHashMap<String, Mutex>()

    /** Separate narrow lock for operator directory mutations (`CNC-4`). */
    private val operatorAdminMutex = Mutex()

    private suspend fun <T> withTaskLock(taskId: String, block: suspend () -> T): T =
        taskMutexes.computeIfAbsent(taskId) { Mutex() }.withLock { block() }

    override suspend fun view(taskId: String): V31TaskView = ledger.project(taskId)

    override suspend fun freeze(
        repository: RepositoryRef,
        contractText: String,
        files: Map<String, ByteArray>,
        token: String,
    ): V31ActionResult {
        val taskId = runCatching { Btc12Contract.parse(contractText).taskId }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        return if (taskId != null) {
            withTaskLock(taskId) { freezeUnlocked(repository, contractText, files, token) }
        } else {
            freezeUnlocked(repository, contractText, files, token)
        }
    }

    override suspend fun issueResponse(
        repository: RepositoryRef,
        taskId: String,
        agentId: String,
        assignmentId: String,
    ): V31ActionResult = withTaskLock(taskId) { issueResponseUnlocked(repository, taskId, agentId, assignmentId) }

    /**
     * No mechanism of the app verifies that an agent ran its checks, so the flag that a caller
     * supplies is ignored and a submission is always recorded as not agent-verified.
     */
    override suspend fun submitResponse(
        repository: RepositoryRef,
        taskId: String,
        responseId: String,
        files: Map<String, ByteArray>,
        agentVerified: Boolean,
    ): V31ActionResult = withTaskLock(taskId) { submitResponseUnlocked(repository, taskId, responseId, files, false) }

    override suspend fun signOff(
        taskId: String,
        responseId: String,
        token: String,
        decision: SignOffDecision,
        reason: String?,
    ): V31ActionResult = withTaskLock(taskId) { signOffUnlocked(taskId, responseId, token, decision, reason) }

    override suspend fun transfer(repository: RepositoryRef, taskId: String, responseId: String): V31ActionResult =
        withTaskLock(taskId) { transferUnlocked(repository, taskId, responseId) }

    override suspend fun deliver(repository: RepositoryRef, taskId: String, targetBranch: String): V31ActionResult =
        withTaskLock(taskId) { deliverUnlocked(repository, taskId, targetBranch) }

    override suspend fun authorizeRebuild(
        taskId: String,
        newBaseSha: String,
        token: String,
        reason: String,
    ): V31ActionResult = withTaskLock(taskId) { authorizeRebuildUnlocked(taskId, newBaseSha, token, reason) }

    override suspend fun grantOperator(token: String, grantorToken: String?): V31ActionResult = operatorAdminMutex.withLock {
        val administration = operatorAdministration
            ?: return@withLock V31ActionResult.refused("The directory of operators cannot be written here.")
        val verifier = operatorVerifier
            ?: return@withLock V31ActionResult.refused("No verifier of operators is configured.")
        if (token.isBlank()) {
            return@withLock V31ActionResult.refused("A token is needed to verify the operator.")
        }
        val candidate = verifier.verify(token).getOrElse { error ->
            return@withLock V31ActionResult.refused("The operator could not be verified: " + (error.message ?: "unknown error"))
        }
        val bootstrap = administration.isEmpty()
        val grantor: String? = if (bootstrap) {
            if (grantorToken != null) {
                return@withLock V31ActionResult.refused("The directory is empty, so no grantor is needed.")
            }
            null
        } else {
            if (grantorToken.isNullOrBlank()) {
                return@withLock V31ActionResult.refused("Operators exist, so an existing signer must grant the new operator.")
            }
            val identity = verifier.verify(grantorToken).getOrElse { error ->
                return@withLock V31ActionResult.refused("The grantor could not be verified: " + (error.message ?: "unknown error"))
            }
            val roles = operatorDirectoryRoles(administration, identity.subject)
            if (OperatorRole.SIGNER !in roles) {
                return@withLock V31ActionResult.refused("The grantor is not a signer, so they cannot add operators.")
            }
            identity.subject
        }
        val at = now()
        OperatorRole.entries.forEach { role -> administration.grant(candidate.subject, role) }
        store.append(
            OPERATOR_GRANT_KIND,
            jsonObject(
                "subject" to JsonValue.Text(candidate.subject),
                "roles" to JsonValue.Text(OperatorRole.entries.joinToString(",") { it.name }),
                "grantor" to (grantor?.let { JsonValue.Text(it) } ?: JsonValue.Null),
                "bootstrap" to JsonValue.Text(bootstrap.toString()),
                "at" to JsonValue.Text(at),
            ),
            at,
        )
        V31ActionResult.done(
            listOf(candidate.subject + " is now an operator" + (if (bootstrap) " (first operator)." else ".")),
            mapOf("subject" to candidate.subject),
        )
    }

    private suspend fun operatorDirectoryRoles(administration: OperatorAdministration, subject: String): Set<OperatorRole> =
        (administration as? OperatorDirectory)?.rolesOf(subject) ?: emptySet()

    private suspend fun freezeUnlocked(
        repository: RepositoryRef,
        contractText: String,
        files: Map<String, ByteArray>,
        token: String,
    ): V31ActionResult {
        val at = now()
        val build = DossierBuilder().build(contractText, files)
        val tree = build.tree ?: return V31ActionResult.refused(build.problems)
        val contract = try {
            Btc12Contract.parse(contractText)
        } catch (error: Exception) {
            return V31ActionResult.refused("The contract could not be read: " + (error.message ?: "unknown error"))
        }
        val taskId = contract.taskId ?: return V31ActionResult.refused("The contract names no task.")
        val verifier = operatorVerifier
            ?: return V31ActionResult.refused("No verifier of operators is configured, so the task is not frozen.")
        val operator = verifier.verify(token).getOrElse { error ->
            return V31ActionResult.refused("The operator could not be verified: " + (error.message ?: "unknown error"))
        }
        if (contract.createdBy != operator.subject) {
            return V31ActionResult.refused(
                "The contract names " + (contract.createdBy ?: "no one") + " as its creator, but the verified operator is " +
                    operator.subject + ". Nothing is frozen.",
            )
        }
        val contractRepo = contract.repositorySlug
        if (contractRepo != null && contractRepo != repository.fullName) {
            return V31ActionResult.refused(
                "The contract belongs to " + contractRepo + ", not " + repository.fullName + ".",
            )
        }
        val existing = ledger.baseline(taskId)
        if (existing != null && existing.contractSha != contract.contractSha) {
            return V31ActionResult.refused(
                "The task " + taskId + " is already frozen with another contract. A correction needs a new task.",
            )
        }
        val manifest = tree.file(V31.MANIFEST_PATH)?.let { file ->
            try {
                ContextManifest.parse(String(file.bytes, Charsets.UTF_8))
            } catch (error: Exception) {
                null
            }
        }
        val scanned = files + (V31.CONTRACT_PATH to contractText.toByteArray(Charsets.UTF_8))
        val outcome = FreezeGate.evaluate(
            FreezeInput(
                contract = contract,
                dossier = tree,
                manifest = manifest,
                dossierTreeSha = dossierProvisioner.treeShaOf(tree),
                frozenAt = at,
                secretScanStatus = scanStatus(scanned),
            ),
        )
        val baseline = outcome.baseline
        if (!outcome.passed || baseline == null) {
            return V31ActionResult.refused(outcome.failures.map { it.gate + " " + it.code + ": " + it.message })
        }
        val title = contract.document.obj("task")?.string("title")?.takeIf { it.isNotBlank() } ?: taskId
        val freezePrep = transitionAdapter?.beginFreeze(
            repository = repository,
            taskId = taskId,
            title = title,
            baseSha = baseline.baseSha,
            contractDigest = baseline.contractSha,
            operatorSubject = operator.subject,
        )
        if (freezePrep is V31TransitionAdapter.FreezePrep.Refused) {
            return V31ActionResult.refused(freezePrep.reason)
        }
        val provision = try {
            dossierProvisioner.provision(repository, contractText, files)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val reason = error.message?.takeIf { it.isNotBlank() } ?: "Dossier provisioning failed."
            if (freezePrep is V31TransitionAdapter.FreezePrep.Ready) {
                transitionAdapter.onFreezeFailed(taskId, freezePrep.operationId, reason)
            }
            return V31ActionResult.refused(reason)
        }
        if (provision.problems.isNotEmpty()) {
            if (freezePrep is V31TransitionAdapter.FreezePrep.Ready) {
                transitionAdapter.onFreezeFailed(taskId, freezePrep.operationId, provision.problems.joinToString("; "))
            }
            return V31ActionResult.refused(provision.problems)
        }
        if (existing == null) {
            ledger.recordBaseline(baseline, at)
        }
        if (freezePrep is V31TransitionAdapter.FreezePrep.Ready) {
            transitionAdapter.completeFreeze(repository, baseline, freezePrep.operationId, provision.commitSha)
        }
        return V31ActionResult.done(
            listOf("The task " + taskId + " is frozen on " + baseline.baseSha + "."),
            mapOf("task_id" to taskId, "commit_sha" to provision.commitSha),
        )
    }

    private suspend fun issueResponseUnlocked(
        repository: RepositoryRef,
        taskId: String,
        agentId: String,
        assignmentId: String,
    ): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        if (baseline.repository != repository.fullName) {
            return V31ActionResult.refused(
                "The task " + taskId + " belongs to " + baseline.repository + ", not " + repository.fullName + ".",
            )
        }
        if (agentId.isBlank()) {
            return V31ActionResult.refused("A response needs the agent that works on it.")
        }
        if (!ASSIGNMENT_ID.matches(assignmentId)) {
            return V31ActionResult.refused("The assignment identifier does not match asgn-<10 to 32 lowercase letters or digits>.")
        }
        val head = gitHub.readBranchHead(repository, V31.taskBranch(taskId))
            ?: return V31ActionResult.refused("The branch of the task does not exist.")
        val issuedAt = clock().truncatedTo(ChronoUnit.SECONDS)
        val expiresAt = issuedAt.plus(credentialLifetime).toString()
        val responseId = "resp-" + (ledger.issuances(taskId).size + 1).toString().padStart(4, '0') + "-" + ids().take(8)
        val issuance = ResponseIssuance(
            taskId = taskId,
            responseId = responseId,
            agentId = agentId,
            assignmentId = assignmentId,
            contractSha = baseline.contractSha,
            dossierManifestSha = baseline.dossierManifestSha,
            taskIssueHeadSha = head,
            issueBaseSha = head,
            permittedBranch = V31.responseBranch(taskId, responseId),
            permittedWriteRoots = ResponseWritePolicy.WRITABLE_ROOTS,
            credentialId = "cred-" + ids().take(12),
            issuedAt = issuedAt.toString(),
            credentialExpiresAt = expiresAt,
            expectedDeliveryMode = "unified_diff_v1",
        )
        val result = responseBranchProvisioner.issue(repository, issuance, expiresAt)
        if (result.problems.isNotEmpty()) {
            return V31ActionResult.refused(result.problems)
        }
        ledger.recordIssuance(issuance, issuedAt.toString())
        transitionAdapter?.onResponseIssued(repository, issuance)?.let { return V31ActionResult.refused(it) }
        return V31ActionResult.done(
            listOf("The response " + responseId + " is issued on " + issuance.permittedBranch + "."),
            mapOf(
                "response_id" to responseId,
                "branch" to issuance.permittedBranch,
                "credential_id" to issuance.credentialId,
                "expires_at" to expiresAt,
            ),
        )
    }

    private suspend fun submitResponseUnlocked(
        repository: RepositoryRef,
        taskId: String,
        responseId: String,
        files: Map<String, ByteArray>,
        agentVerified: Boolean,
    ): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        if (baseline.repository != repository.fullName) {
            return V31ActionResult.refused(
                "The task " + taskId + " belongs to " + baseline.repository + ", not " + repository.fullName + ".",
            )
        }
        val issuance = ledger.issuance(taskId, responseId)
            ?: return V31ActionResult.refused("The response " + responseId + " was never issued for this task.")
        val state = stateOf(taskId, responseId)
        if (state != ResponseState.ISSUED) {
            return V31ActionResult.refused("The response is " + state + ". Only an issued response takes a submission; a correction is a new response.")
        }
        val at = now()
        val base = try {
            treeReader.read(repository, issuance.issueBaseSha).tree
        } catch (error: IllegalStateException) {
            return V31ActionResult.refused(error.message ?: "The base of the response could not be read.")
        }
        val dossier = DossierTree.of(base.filterKeys { it.startsWith(V31.DOSSIER_NAMESPACE) })
        val intake = responseIntake.submit(repository, issuance, files, dossier, baseline, false)
        if (intake.problems.isNotEmpty()) {
            return V31ActionResult.refused(intake.problems)
        }
        val submission = ResponseSubmission(
            taskId = taskId,
            responseId = responseId,
            revision = 1,
            supersedesCommitSha = null,
            commitSha = intake.commitSha,
            contractSha = issuance.contractSha,
            dossierManifestSha = issuance.dossierManifestSha,
            issueBaseSha = issuance.issueBaseSha,
            transport = "unified_diff_v1",
            agentVerified = intake.agentVerified,
            submittedAt = at,
        )
        val registered = registry.register(submission, at)
        if (!registered.accepted) {
            return V31ActionResult.refused(registered.reason)
        }
        moveState(responseId, ResponseState.ISSUED, ResponseState.IN_PROGRESS, "gitana", at, "The agent handed the response over.")
        moveState(responseId, ResponseState.IN_PROGRESS, ResponseState.SUBMITTED, "gitana", at, "The response is on its branch.")
        transitionAdapter?.onSubmissionRecorded(submission)?.let { return V31ActionResult.refused(it) }
        return validate(repository, baseline, issuance, submission, base, dossier, at)
    }

    private suspend fun signOffUnlocked(
        taskId: String,
        responseId: String,
        token: String,
        decision: SignOffDecision,
        reason: String?,
    ): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val authority = signOffAuthority
            ?: return V31ActionResult.refused("No operator is configured, so nobody can sign off. Add an operator first.")
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        val state = stateOf(taskId, responseId)
        if (state != ResponseState.VALIDATED) {
            return V31ActionResult.refused("The response is " + state + ". Only a validated response can be signed off.")
        }
        val latest = ledger.latestSubmission(taskId, responseId)
            ?: return V31ActionResult.refused("The response has no submission.")
        val validation = ledger.validations(taskId, responseId)
            .lastOrNull { it.responseCommitSha == latest.commitSha && it.accepted }
            ?: return V31ActionResult.refused("The latest submission has no accepted validation.")
        val at = now()
        val result = authority.signOff(
            taskId = taskId,
            responseId = responseId,
            responseCommitSha = latest.commitSha,
            contractSha = baseline.contractSha,
            dossierManifestSha = baseline.dossierManifestSha,
            validation = validation,
            token = token,
            decision = decision,
            at = at,
            reason = reason,
        )
        val record = result.getOrElse { error ->
            return V31ActionResult.refused(error.message ?: "The sign-off was refused.")
        }
        val target = if (decision == SignOffDecision.ACCEPT) ResponseState.SIGNED_OFF else ResponseState.REJECTED
        moveState(responseId, ResponseState.VALIDATED, target, record.operatorSubject, at, reason)
        transitionAdapter?.onSignOffRecorded(taskId, responseId, decision, record, latest.commitSha, reason)
            ?.let { return V31ActionResult.refused(it) }
        return V31ActionResult.done(
            listOf("The response is " + target + " by " + record.operatorSubject + "."),
            mapOf("sign_off_record_id" to record.recordId),
        )
    }

    private suspend fun transferUnlocked(repository: RepositoryRef, taskId: String, responseId: String): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val executor = transferExecutor
            ?: return V31ActionResult.refused("The transfer is not available: its provider adapters are missing.")
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        if (baseline.repository != repository.fullName) {
            return V31ActionResult.refused(
                "The task " + taskId + " belongs to " + baseline.repository + ", not " + repository.fullName + ".",
            )
        }
        val state = stateOf(taskId, responseId)
        if (state != ResponseState.SIGNED_OFF) {
            return V31ActionResult.refused("The response is " + state + ". Only a signed-off response can be transferred.")
        }
        transitionAdapter?.checkTransferReady(taskId, responseId)?.let { return V31ActionResult.refused(it) }
        val submission = ledger.latestSubmission(taskId, responseId)
            ?: return V31ActionResult.refused("The response has no submission.")
        val signOff = ledger.signOffs(taskId, responseId)
            .lastOrNull { it.responseCommitSha == submission.commitSha && it.decision == SignOffDecision.ACCEPT }
            ?: return V31ActionResult.refused("The latest submission has no accepting sign-off.")
        val validation = ledger.validationById(signOff.validationRecordId)
            ?: return V31ActionResult.refused("The validation that the sign-off names is not in the store.")
        val issuance = ledger.issuance(taskId, responseId)
            ?: return V31ActionResult.refused("The response was never issued for this task.")
        val contract = loadContract(repository, issuance, baseline.contractSha)
            ?: return V31ActionResult.refused("The contract of the task could not be read back from the task branch.")
        val content = try {
            readResponse(repository, submission.commitSha)
        } catch (error: IllegalStateException) {
            return V31ActionResult.refused(error.message ?: "The response could not be read.")
        }
        val patches = try {
            parsePatches(content.deliverables)
        } catch (error: IllegalStateException) {
            return V31ActionResult.refused(error.message ?: "A patch could not be read.")
        }
        val at = now()
        val transferPrep = transitionAdapter?.beginTransfer(taskId, responseId, submission.commitSha)
        if (transferPrep is V31TransitionAdapter.TransferPrep.Refused) {
            return V31ActionResult.refused(transferPrep.reason)
        }
        val transferOpId = (transferPrep as? V31TransitionAdapter.TransferPrep.Ready)?.operationId
        moveState(responseId, ResponseState.SIGNED_OFF, ResponseState.QUEUED, "gitana", at, "The transfer starts.")
        val outcome = executor.transfer(
            TransferInput(
                taskId = taskId,
                responseId = responseId,
                submission = submission,
                signOff = signOff,
                validation = validation,
                baseline = baseline,
                contract = contract,
                dependencyGraph = DependencyGraph(emptyMap()),
                dependencies = DependencySnapshot(emptyMap(), emptyMap()),
                acceptedPatches = patches,
                reportPaths = content.reports.keys.toList(),
                fromState = ResponseState.QUEUED,
                holder = "transfer:$taskId:$responseId:${ids().take(8)}",
                at = at,
            ),
        )
        transitionAdapter?.onTransferOutcome(taskId, responseId, transferOpId, outcome)
        return when (outcome.status) {
            TransferStatus.TRANSFERRED -> {
                moveState(responseId, ResponseState.QUEUED, ResponseState.TRANSFERRED, "gitana", at, null)
                V31ActionResult.done(
                    listOf("The accepted work of " + responseId + " is on the task branch."),
                    mapOf("task_head_sha" to (outcome.record?.resultingTaskHeadSha ?: "")),
                )
            }

            TransferStatus.CONFLICT -> {
                moveState(responseId, ResponseState.QUEUED, ResponseState.CONFLICT, "gitana", at, "The transfer met a conflict.")
                V31ActionResult.refused(outcome.conflicts.map { it.path + ": " + it.reason })
            }

            else -> V31ActionResult.refused(
                outcome.failures.map { it.gate + " " + it.code + ": " + it.message }
                    .ifEmpty { listOf("The transfer ended as " + outcome.status + ".") },
            )
        }
    }

    private suspend fun deliverUnlocked(repository: RepositoryRef, taskId: String, targetBranch: String): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val manager = deliveryManager
            ?: return V31ActionResult.refused("The delivery is not available: its provider adapters are missing.")
        val runner = acceptanceRunner
            ?: return V31ActionResult.refused("No acceptance runner is configured, so the delivery cannot be checked.")
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        if (baseline.repository != repository.fullName) {
            return V31ActionResult.refused(
                "The task " + taskId + " belongs to " + baseline.repository + ", not " + repository.fullName + ".",
            )
        }
        val view = ledger.project(taskId)
        val inFlight = view.responses.filter { it.state in IN_FLIGHT }.map { it.responseId }
        val transfers = ledger.transfers(taskId)
        if (transfers.isEmpty()) {
            return V31ActionResult.refused("No response is transferred yet, so there is nothing to deliver.")
        }
        val issuance = ledger.issuances(taskId).firstOrNull()
            ?: return V31ActionResult.refused("The task has no issued response.")
        val contract = loadContract(repository, issuance, baseline.contractSha)
            ?: return V31ActionResult.refused("The contract of the task could not be read back from the task branch.")
        val accepted = mutableListOf<AcceptedTransferInput>()
        val scanned = linkedMapOf<String, ByteArray>()
        for (transfer in transfers) {
            val submission = ledger.submissions(taskId, transfer.responseId)
                .firstOrNull { it.commitSha == transfer.responseCommitSha }
                ?: return V31ActionResult.refused("The submission of " + transfer.responseId + " is not in the store.")
            val validation = ledger.validationById(transfer.validationRecordId)
                ?: return V31ActionResult.refused("The validation of " + transfer.responseId + " is not in the store.")
            val signOff = ledger.signOffs(taskId, transfer.responseId)
                .firstOrNull { it.recordId == transfer.signOffRecordId }
                ?: return V31ActionResult.refused("The sign-off of " + transfer.responseId + " is not in the store.")
            val content = try {
                readResponse(repository, submission.commitSha)
            } catch (error: IllegalStateException) {
                return V31ActionResult.refused(error.message ?: "A response could not be read.")
            }
            val patches = try {
                parsePatches(content.deliverables)
            } catch (error: IllegalStateException) {
                return V31ActionResult.refused(error.message ?: "A patch could not be read.")
            }
            content.deliverables.forEach { (path, bytes) -> scanned[transfer.responseId + ":" + path] = bytes }
            accepted += AcceptedTransferInput(submission, validation, signOff, transfer, patches)
        }
        val at = now()
        val rebuildAuth = ledger.rebuildAuthorization(taskId)
        val deliveryPrep = transitionAdapter?.beginDelivery(
            taskId = taskId,
            targetBranch = targetBranch,
            baseSha = baseline.baseSha,
            rebuildAuthorized = rebuildAuth != null,
        )
        if (deliveryPrep is V31TransitionAdapter.DeliveryPrep.Refused) {
            return V31ActionResult.refused(deliveryPrep.reason)
        }
        val deliveryReady = deliveryPrep as? V31TransitionAdapter.DeliveryPrep.Ready
        val deliveryId = deliveryReady?.deliveryId
        val deliveryOpId = deliveryReady?.operationId
        val outcome = manager.deliver(
            DeliveryInput(
                taskId = taskId,
                contract = contract,
                baseline = baseline,
                targetBranch = targetBranch,
                acceptedTransfers = accepted,
                unresolvedRequiredResponses = inFlight,
                rebuildAuthorization = rebuildAuth,
                acceptanceRunner = runner,
                secretScanStatus = scanStatus(scanned),
                at = at,
            ),
        )
        transitionAdapter?.onDeliveryOutcome(
            repository = repository,
            taskId = taskId,
            deliveryId = deliveryId,
            targetBranch = targetBranch,
            outcome = outcome,
            operationId = deliveryOpId,
        )
        return when (outcome.status) {
            DeliveryStatus.DELIVERED -> V31ActionResult.done(
                listOf("The delivery is ready as a pull request."),
                mapOf(
                    "pull_request_url" to (outcome.pullRequest?.url ?: ""),
                    "pull_request_number" to (outcome.pullRequest?.number?.toString() ?: ""),
                ),
            )

            DeliveryStatus.PAUSED_STALE_MAIN -> V31ActionResult.refused(
                "The target branch moved after the task began. An operator has to authorize a rebuild before the delivery can go on.",
            )

            DeliveryStatus.CONFLICT -> V31ActionResult.refused(
                outcome.conflicts.map { "Conflict on " + it }.ifEmpty { listOf("The delivery met a conflict.") },
            )

            else -> V31ActionResult.refused(
                outcome.failures.map { it.gate + " " + it.code + ": " + it.message }
                    .ifEmpty { listOf("The delivery ended as " + outcome.status + ".") },
            )
        }
    }

    private suspend fun authorizeRebuildUnlocked(
        taskId: String,
        newBaseSha: String,
        token: String,
        reason: String,
    ): V31ActionResult {
        transitionAdapter?.checkDossierProfile(taskId)?.let { return V31ActionResult.refused(it) }
        val authority = rebuildAuthority
            ?: return V31ActionResult.refused("No operator is configured, so nobody can authorize a rebuild. Add an operator first.")
        val baseline = ledger.baseline(taskId) ?: return V31ActionResult.refused("The task is not frozen.")
        val result = authority.authorizeRebuild(
            taskId = taskId,
            originalBaseSha = baseline.baseSha,
            newBaseSha = newBaseSha,
            token = token,
            at = now(),
            reason = reason,
        )
        val record = result.getOrElse { error ->
            return V31ActionResult.refused(error.message ?: "The rebuild was refused.")
        }
        transitionAdapter?.onRebuildAuthorized(taskId, newBaseSha, record)
        return V31ActionResult.done(
            listOf("The rebuild on " + newBaseSha + " is authorized by " + record.operatorSubject + "."),
            mapOf("authorization_record_id" to record.recordId),
        )
    }

    /** Runs the gate of the response over the commit that the intake wrote, and records the verdict. */
    private suspend fun validate(
        repository: RepositoryRef,
        baseline: com.inscopexlabs.gitana.bbranch.v31.records.TaskBaselineRecord,
        issuance: ResponseIssuance,
        submission: ResponseSubmission,
        baseTree: Map<String, ByteArray>,
        dossier: DossierTree,
        at: String,
    ): V31ActionResult {
        val contract = loadContract(repository, issuance, baseline.contractSha)
            ?: return V31ActionResult.refused("The contract of the task could not be read back from the task branch.")
        val content = try {
            readResponse(repository, submission.commitSha)
        } catch (error: IllegalStateException) {
            return V31ActionResult.refused(error.message ?: "The response could not be read.")
        }
        val ancestry = ancestryOf(repository, submission.commitSha, issuance.issueBaseSha)
        val changed = gitHub.compareChanges(repository, issuance.issueBaseSha, submission.commitSha).map { it.path }
        val outcome = ResponseGate.evaluate(
            ResponseGateInput(
                issuance = issuance,
                submission = submission,
                contract = contract,
                baseline = baseline,
                inheritedDossier = dossier,
                deliverables = content.deliverables,
                reports = content.reports,
                baseTree = baseTree,
                ancestry = ancestry,
                changedPaths = changed,
                secretScanStatus = scanStatus(content.deliverables + content.reports),
            ),
        )
        val approved = if (outcome.accepted) {
            try {
                parsePatches(content.deliverables).flatMap { patch -> patch.files.map { it.effectivePath } }.distinct()
            } catch (error: IllegalStateException) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val failed = outcome.failedGates
        val record = ledger.recordValidation(
            ValidationRecord(
                taskId = issuance.taskId,
                responseId = issuance.responseId,
                responseCommitSha = submission.commitSha,
                issueBaseSha = issuance.issueBaseSha,
                contractSha = issuance.contractSha,
                dossierManifestSha = issuance.dossierManifestSha,
                accepted = outcome.accepted,
                gatesPassed = GATES.filter { it !in failed },
                gatesFailed = failed,
                approvedPaths = approved,
                deliverableDigests = content.deliverables.mapValues { sha256Hex(it.value) },
                recordedAt = at,
            ),
            at,
        )
        return if (outcome.accepted) {
            moveState(issuance.responseId, ResponseState.SUBMITTED, ResponseState.VALIDATED, "gitana", at, null)
            transitionAdapter?.onValidationRecorded(record, failureReason = null)
            V31ActionResult.done(
                listOf("The response passed every gate and waits for an operator."),
                mapOf("response_id" to issuance.responseId, "validation_record_id" to record.recordId, "commit_sha" to submission.commitSha),
            )
        } else {
            val failureMessages = outcome.failures.map { it.gate + " " + it.code + ": " + it.message }
            moveState(issuance.responseId, ResponseState.SUBMITTED, ResponseState.REJECTED, "gitana", at, "The gate refused it.")
            transitionAdapter?.onValidationRecorded(record, failureReason = failureMessages.joinToString("; "))
            V31ActionResult(
                ok = false,
                messages = failureMessages,
                data = mapOf("response_id" to issuance.responseId, "validation_record_id" to record.recordId),
            )
        }
    }

    /** The files of a response commit, split into its deliverables and its reports. */
    private class ResponseContent(val deliverables: Map<String, ByteArray>, val reports: Map<String, ByteArray>)

    private suspend fun readResponse(repository: RepositoryRef, commitSha: String): ResponseContent {
        val tree = treeReader.read(repository, commitSha).tree
        return ResponseContent(
            deliverables = tree.filterKeys { it.startsWith(V31.DELIVERABLES_ROOT) },
            reports = tree.filterKeys { it.startsWith(V31.REPORTS_ROOT) },
        )
    }

    /** The first-parent chain from the commit down to the issue base, newest first. */
    private suspend fun ancestryOf(repository: RepositoryRef, commitSha: String, issueBaseSha: String): List<String> {
        val chain = mutableListOf<String>()
        var current: String? = commitSha
        while (current != null && chain.size < MAX_ANCESTRY) {
            chain += current
            if (current == issueBaseSha) {
                break
            }
            current = gitHub.readCommitInfo(repository, current).parents.firstOrNull()
        }
        return chain
    }

    /** Reads the contract back from the task branch and refuses it when it is not the frozen one. */
    private suspend fun loadContract(repository: RepositoryRef, issuance: ResponseIssuance, expectedSha: String): Btc12Contract? {
        val bytes = gitHub.readFileAtCommit(repository, issuance.issueBaseSha, V31.CONTRACT_PATH) ?: return null
        val contract = try {
            Btc12Contract.parse(String(bytes, Charsets.UTF_8))
        } catch (error: Exception) {
            return null
        }
        return if (contract.contractSha == expectedSha) contract else null
    }

    private fun parsePatches(deliverables: Map<String, ByteArray>): List<ParsedPatch> =
        deliverables.map { (path, bytes) ->
            when (val parsed = UnifiedDiffParser.parse(String(bytes, Charsets.UTF_8), path)) {
                is PatchParseResult.Success -> parsed.patch
                is PatchParseResult.Failure -> throw IllegalStateException(
                    "The patch " + path + " was refused: " + parsed.rejections.joinToString("; ") { it.message },
                )
            }
        }

    private fun scanStatus(files: Map<String, ByteArray>): SecretScanStatus =
        secretScan?.scan(files) ?: SecretScanStatus.UNAVAILABLE

    private fun stateOf(taskId: String, responseId: String): ResponseState? =
        ledger.project(taskId).responses.firstOrNull { it.responseId == responseId }?.state

    /** Records a move that the lifecycle allows; a move that it refuses is left out of the audit trail. */
    private fun moveState(responseId: String, from: ResponseState, to: ResponseState, actor: String, at: String, note: String?) {
        val move = ResponseLifecycle.move(responseId, from, to, actor, at, note)
        if (move.isSuccess) {
            ledger.recordStateMove(responseId, from, to, actor, at, note)
        }
    }

    private fun now(): String = clock().truncatedTo(ChronoUnit.SECONDS).toString()

    private companion object {

        val ASSIGNMENT_ID: Regex = Regex("^asgn-[a-z0-9]{10,32}$")

        val GATES: List<String> = listOf("R1", "R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10")

        const val MAX_ANCESTRY: Int = 200

        const val OPERATOR_GRANT_KIND: String = "operator-grant"

        /** The states in which a response holds work that a delivery must not leave behind. */
        val IN_FLIGHT: Set<ResponseState> = setOf(
            ResponseState.SUBMITTED,
            ResponseState.VALIDATED,
            ResponseState.SIGNED_OFF,
            ResponseState.QUEUED,
            ResponseState.CONFLICT,
        )
    }
}
