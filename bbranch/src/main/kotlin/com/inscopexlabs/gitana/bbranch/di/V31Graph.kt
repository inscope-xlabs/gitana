package com.inscopexlabs.gitana.bbranch.di

import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.github.BBranchGitHubPort
import com.inscopexlabs.gitana.bbranch.provision.OperationJournal
import com.inscopexlabs.gitana.bbranch.v31.delivery.AcceptanceCheckRunner
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryBranchCommitter
import com.inscopexlabs.gitana.bbranch.v31.delivery.DeliveryManager
import com.inscopexlabs.gitana.bbranch.v31.delivery.PullRequestClient
import com.inscopexlabs.gitana.bbranch.v31.delivery.RebuildAuthority
import com.inscopexlabs.gitana.bbranch.v31.delivery.TargetBranchReader
import com.inscopexlabs.gitana.bbranch.v31.provision.DossierProvisioner
import com.inscopexlabs.gitana.bbranch.v31.records.FileTrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.records.TrustedRecordStore
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseBranchProvisioner
import com.inscopexlabs.gitana.bbranch.v31.response.ResponseIntake
import com.inscopexlabs.gitana.bbranch.v31.transfer.FileTransferLock
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorAdministration
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorDirectory
import com.inscopexlabs.gitana.bbranch.v31.transfer.OperatorIdentityVerifier
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffAuthority
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffStore
import com.inscopexlabs.gitana.bbranch.v31.transfer.TaskHeadReader
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferCommitter
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferExecutor
import com.inscopexlabs.gitana.bbranch.v31.transfer.TransferLock
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31SecretScan
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31Workflow
import com.inscopexlabs.gitana.bbranch.v31.workflow.V31WorkflowService
import java.io.File

/**
 * The adapters that the trusted transfer and delivery paths of POC v3.1 need from the
 * provider and from the operator identity.
 *
 * The module defines these as interfaces and ships only in-memory test doubles for them.
 * The graph never substitutes a double: a path whose adapter is missing is not built, and
 * the missing adapter is visible in [V31Graph.missingAdapters].
 *
 * @property taskHeads the reader of the head of a task branch.
 * @property transferCommitter the committer that writes a transfer onto the task branch.
 * @property targetHeads the reader of the head of the target branch (`main`).
 * @property deliveryCommitter the committer that writes the delivery branch.
 * @property pullRequests the client that opens the final pull request.
 * @property operatorVerifier the verifier of the identity of an operator.
 * @property operatorDirectory the operators that may sign off, reject or authorize a rebuild.
 */
class V31Adapters(
    val taskHeads: TaskHeadReader? = null,
    val transferCommitter: TransferCommitter? = null,
    val targetHeads: TargetBranchReader? = null,
    val deliveryCommitter: DeliveryBranchCommitter? = null,
    val pullRequests: PullRequestClient? = null,
    val operatorVerifier: OperatorIdentityVerifier? = null,
    val operatorDirectory: OperatorDirectory? = null,
    val secretScan: V31SecretScan? = null,
    val acceptanceRunner: AcceptanceCheckRunner? = null,
)

/**
 * The composition root of the POC v3.1 services (phases 0 to 5).
 *
 * Every service takes its collaborators by constructor injection. The services that need
 * only the provider port and the journal are always built. The services of the trusted
 * transfer and delivery paths need adapters that the provider and the operator identity
 * supply; they are built when every adapter they need is present, and are `null` otherwise.
 * The gates (`FreezeGate`, `ResponseGate`, `TransferGate`, `DeliveryGate`) are stateless
 * objects that the services call themselves, so there is nothing to construct for them.
 *
 * @param gitHub the provider port.
 * @param journal the journal that makes the commits idempotent.
 * @param rootDirectory the private directory of the v3.1 records.
 * @param adapters the adapters of the trusted paths.
 */
class V31Graph(
    gitHub: BBranchGitHubPort,
    journal: OperationJournal,
    rootDirectory: File,
    adapters: V31Adapters = V31Adapters(),
    val transitionBoundary: TaskTransitionBoundary? = null,
    /** The durable lock that serializes transfers of one task across restarts (`CNC-3`, `PIR-007`). */
    val transferLock: TransferLock = FileTransferLock(File(rootDirectory, "locks")),
) {

    /** The append-only, hash-chained store of the trusted records. */
    val trustedRecords: TrustedRecordStore =
        FileTrustedRecordStore(File(rootDirectory, "trusted-records.jsonl"))

    /** Phase 1: writes the dossier onto the task branch. */
    val dossierProvisioner: DossierProvisioner = DossierProvisioner(gitHub = gitHub, journal = journal)

    /** Phase 2: cuts the response branch and issues its grant. */
    val responseBranchProvisioner: ResponseBranchProvisioner = ResponseBranchProvisioner(
        gitHub = gitHub,
        journal = journal,
    )

    /** Phase 2/3: writes the response that an agent handed over onto its response branch. */
    val responseIntake: ResponseIntake = ResponseIntake(gitHub = gitHub, journal = journal)

    /** Phase 4: reads the sign-offs recorded in the trusted store. */
    val signOffStore: SignOffStore = SignOffStore(trustedRecords)

    /** Phase 4: records an authenticated sign-off. Null until the operator adapters exist. */
    val signOffAuthority: SignOffAuthority? =
        if (adapters.operatorDirectory != null && adapters.operatorVerifier != null) {
            SignOffAuthority(
                store = trustedRecords,
                directory = adapters.operatorDirectory,
                verifier = adapters.operatorVerifier,
            )
        } else {
            null
        }

    /** Phase 5: authorizes a delivery rebuild after `main` moved. Null until the operator adapters exist. */
    val rebuildAuthority: RebuildAuthority? =
        if (adapters.operatorDirectory != null && adapters.operatorVerifier != null) {
            RebuildAuthority(
                store = trustedRecords,
                directory = adapters.operatorDirectory,
                verifier = adapters.operatorVerifier,
            )
        } else {
            null
        }

    /** Phase 4: moves accepted work into the task branch. Null until the transfer adapters exist. */
    val transferExecutor: TransferExecutor? =
        if (adapters.transferCommitter != null && adapters.taskHeads != null) {
            TransferExecutor(
                lock = transferLock,
                committer = adapters.transferCommitter,
                store = trustedRecords,
                heads = adapters.taskHeads,
            )
        } else {
            null
        }

    /** Phase 5: materializes the delivery branch and opens the final PR. Null until the delivery adapters exist. */
    val deliveryManager: DeliveryManager? =
        if (adapters.targetHeads != null &&
            adapters.taskHeads != null &&
            adapters.deliveryCommitter != null &&
            adapters.pullRequests != null
        ) {
            DeliveryManager(
                targetHeads = adapters.targetHeads,
                taskHeads = adapters.taskHeads,
                deliveryCommitter = adapters.deliveryCommitter,
                pullRequests = adapters.pullRequests,
                store = trustedRecords,
            )
        } else {
            null
        }

    /** The names of the adapters that are absent, so that a missing wire is visible and testable. */
    val missingAdapters: List<String> = buildList {
        if (adapters.taskHeads == null) add("taskHeads")
        if (adapters.transferCommitter == null) add("transferCommitter")
        if (adapters.targetHeads == null) add("targetHeads")
        if (adapters.deliveryCommitter == null) add("deliveryCommitter")
        if (adapters.pullRequests == null) add("pullRequests")
        if (adapters.operatorVerifier == null) add("operatorVerifier")
        if (adapters.operatorDirectory == null) add("operatorDirectory")
    }

    /**
     * The workflow of the operator: the single entry point of the screens of POC v3.1.
     *
     * It is always built. An action whose service is missing refuses with the reason, so the
     * screen shows what is absent instead of failing.
     */
    val workflow: V31Workflow = V31WorkflowService(
        gitHub = gitHub,
        store = trustedRecords,
        dossierProvisioner = dossierProvisioner,
        responseBranchProvisioner = responseBranchProvisioner,
        responseIntake = responseIntake,
        signOffAuthority = signOffAuthority,
        rebuildAuthority = rebuildAuthority,
        transferExecutor = transferExecutor,
        deliveryManager = deliveryManager,
        secretScan = adapters.secretScan,
        operatorVerifier = adapters.operatorVerifier,
        operatorAdministration = adapters.operatorDirectory as? OperatorAdministration,
        acceptanceRunner = adapters.acceptanceRunner,
        transitionBoundary = transitionBoundary,
    )

    /**
     * The capabilities that the gates need and that no adapter of the module provides.
     *
     * Without a secret scanner the gates fail closed on every freeze, response and delivery;
     * without an acceptance runner the delivery refuses.
     */
    val missingCapabilities: List<String> = buildList {
        if (adapters.secretScan == null) add("secretScan")
        if (adapters.acceptanceRunner == null) add("acceptanceRunner")
    }
}
