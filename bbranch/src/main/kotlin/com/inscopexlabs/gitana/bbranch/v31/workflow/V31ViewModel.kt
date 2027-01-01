package com.inscopexlabs.gitana.bbranch.v31.workflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.application.TaskLifecycleSnapshot
import com.inscopexlabs.gitana.bbranch.application.TaskTransitionBoundary
import com.inscopexlabs.gitana.bbranch.application.recovery.CredentialAwareRecoveryCoordinator
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
import com.inscopexlabs.gitana.bbranch.ui.workspace.TokenWaitingBannerState
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceCommandMeta
import com.inscopexlabs.gitana.bbranch.ui.workspace.WorkspaceSection
import com.inscopexlabs.gitana.bbranch.v31.transfer.SignOffDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What a screen of the v3.1 workflow shows.
 *
 * @property task the projection of the records of the task.
 * @property busy whether an action is running; a second action is ignored while it is.
 * @property lastResult the result of the latest action, so that a refusal stays on screen.
 */
data class V31UiState(
    val task: V31TaskView,
    val busy: Boolean = false,
    val lastResult: V31ActionResult? = null,
    val repositorySlug: String = "",
    val snapshot: TaskLifecycleSnapshot? = null,
    val recordVersion: Long? = null,
    val lastCommandMeta: WorkspaceCommandMeta? = null,
    val selectedSection: WorkspaceSection? = null,
    val tokenWaiting: TokenWaitingBannerState? = null,
    val lastContractText: String? = null,
    val frozenTaskId: String? = null,
)

/**
 * The view model of the v3.1 workflow of one task (keyed strictly by [taskId]).
 *
 * The view model runs one action at a time, shows its result, and reloads the projection
 * afterwards. It holds no fact of the workflow: whatever a screen shows comes from
 * [V31Workflow.view] and, when supplied, [TaskTransitionBoundary.getSnapshot].
 */
class V31ViewModel(
    private val workflow: V31Workflow,
    private val repository: RepositoryRef,
    private val taskId: String,
    private val transitionBoundary: TaskTransitionBoundary? = null,
    private val credentialRecovery: CredentialAwareRecoveryCoordinator? = null,
) : ViewModel() {

    private var activeRepository: RepositoryRef = repository
    private var activeTaskId: String = taskId

    private val _state = MutableStateFlow(
        V31UiState(
            task = V31TaskView.empty(taskId),
            repositorySlug = repository.fullName.takeIf { repository.owner.isNotBlank() && repository.name.isNotBlank() }.orEmpty(),
        ),
    )

    /** The state of the screen. */
    val state: StateFlow<V31UiState> = _state.asStateFlow()

    init {
        refresh()
    }

    /** Reloads the projection of the task and its boundary snapshot when available. */
    fun refresh() {
        viewModelScope.launch {
            val targetTaskId = activeTaskId
            val task = try {
                if (targetTaskId.isBlank()) V31TaskView.empty(targetTaskId) else workflow.view(targetTaskId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(lastResult = failure(error))
                return@launch
            }
            val snapshot = loadSnapshot(targetTaskId)
            val waiting = loadTokenWaiting(targetTaskId)
            val resolvedRepoSlug = snapshot?.repositorySlug?.takeIf { it.isNotBlank() }
                ?: activeRepository.fullName.takeIf { activeRepository.owner.isNotBlank() && activeRepository.name.isNotBlank() }
                ?: _state.value.repositorySlug
            _state.value = _state.value.copy(
                task = task,
                snapshot = snapshot,
                recordVersion = snapshot?.recordVersion,
                repositorySlug = resolvedRepoSlug,
                tokenWaiting = waiting,
            )
        }
    }

    /** Selects or clears the focused §10.3 workspace section chip. */
    fun selectSection(section: WorkspaceSection?) {
        _state.value = _state.value.copy(selectedSection = section)
    }

    /** Freezes the task from the contract and the dossier files that the operator prepared. */
    fun freeze(contractText: String, files: Map<String, ByteArray>, token: String) =
        freeze(repositoryOverride = activeRepository, contractText = contractText, files = files, token = token)

    /** Freezes a dossier task against an explicit [repositoryOverride] (in-app create flow, ADD-007). */
    fun freeze(
        repositoryOverride: RepositoryRef,
        contractText: String,
        files: Map<String, ByteArray>,
        token: String,
    ) {
        _state.value = _state.value.copy(
            repositorySlug = repositoryOverride.fullName,
            lastContractText = contractText,
        )
        activeRepository = repositoryOverride
        act(
            attemptId = null,
            afterResult = { result ->
                val newTaskId = result.data["task_id"]?.takeIf { it.isNotBlank() }
                if (result.ok && newTaskId != null) {
                    activeTaskId = newTaskId
                    _state.value = _state.value.copy(frozenTaskId = newTaskId)
                }
            },
        ) { workflow.freeze(repositoryOverride, contractText, files, token) }
    }

    /** Issues a response to an agent. */
    fun issueResponse(agentId: String, assignmentId: String) =
        act { workflow.issueResponse(activeRepository, activeTaskId, agentId, assignmentId) }

    /** Submits what an agent handed over. */
    fun submitResponse(responseId: String, files: Map<String, ByteArray>, agentVerified: Boolean = false) =
        act(attemptId = responseId) {
            workflow.submitResponse(activeRepository, activeTaskId, responseId, files, agentVerified)
        }

    /** Accepts a validated response as an authenticated operator. */
    fun acceptResponse(responseId: String, token: String, reason: String? = null) =
        act(attemptId = responseId) {
            workflow.signOff(activeTaskId, responseId, token, SignOffDecision.ACCEPT, reason)
        }

    /** Rejects a validated response as an authenticated operator. */
    fun rejectResponse(responseId: String, token: String, reason: String) =
        act(attemptId = responseId) {
            workflow.signOff(activeTaskId, responseId, token, SignOffDecision.REJECT, reason)
        }

    /** Moves the accepted work of a response into the task branch. */
    fun transfer(responseId: String) =
        act(attemptId = responseId) {
            workflow.transfer(activeRepository, activeTaskId, responseId)
        }

    /** Builds the delivery and opens the pull request. */
    fun deliver(targetBranch: String = "main") =
        act { workflow.deliver(activeRepository, activeTaskId, targetBranch) }

    /** Authorizes a rebuild of the delivery on the new head of the target branch. */
    fun authorizeRebuild(newBaseSha: String, token: String, reason: String) =
        act { workflow.authorizeRebuild(activeTaskId, newBaseSha, token, reason) }

    /** Adds the owner of [token] as an operator; [grantorToken] is the token of an existing signer. */
    fun registerOperator(token: String, grantorToken: String? = null) =
        act { workflow.grantOperator(token, grantorToken) }

    /** Clears the result that the screen shows. */
    fun dismissResult() {
        _state.value = _state.value.copy(lastResult = null)
    }

    private fun act(
        attemptId: String? = null,
        afterResult: (V31ActionResult) -> Unit = {},
        action: suspend () -> V31ActionResult,
    ) {
        if (_state.value.busy) {
            return
        }
        val commandMeta = WorkspaceCommandMeta(
            taskId = activeTaskId,
            expectedRecordVersion = _state.value.recordVersion,
            attemptId = attemptId,
        )
        _state.value = _state.value.copy(
            busy = true,
            lastResult = null,
            lastCommandMeta = commandMeta,
        )
        viewModelScope.launch {
            val result = try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure(error)
            }
            afterResult(result)
            val resolvedTaskId = activeTaskId
            val resolvedMeta = commandMeta.copy(taskId = resolvedTaskId)
            val task = try {
                if (resolvedTaskId.isBlank()) _state.value.task else workflow.view(resolvedTaskId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value.task
            }
            val snapshot = loadSnapshot(resolvedTaskId)
            val waiting = loadTokenWaiting(resolvedTaskId)
            _state.value = _state.value.copy(
                task = task,
                busy = false,
                lastResult = result,
                snapshot = snapshot,
                recordVersion = snapshot?.recordVersion,
                lastCommandMeta = resolvedMeta,
                tokenWaiting = waiting,
            )
        }
    }

    private suspend fun loadSnapshot(targetTaskId: String): TaskLifecycleSnapshot? {
        if (targetTaskId.isBlank()) return null
        return try {
            transitionBoundary?.getSnapshot(targetTaskId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun loadTokenWaiting(targetTaskId: String): TokenWaitingBannerState? {
        val report = credentialRecovery?.resumeState?.value ?: return null
        val filter = targetTaskId.takeIf { it.isNotBlank() }
        return TokenWaitingBannerState.fromReport(report, taskIdFilter = filter)
    }

    private fun failure(error: Exception): V31ActionResult =
        V31ActionResult.refused(error.message ?: (error::class.simpleName ?: "The action failed."))

    /** Creates the view model of a task. */
    class Factory(
        private val workflow: V31Workflow,
        private val repository: RepositoryRef,
        private val taskId: String,
        private val transitionBoundary: TaskTransitionBoundary? = null,
        private val credentialRecovery: CredentialAwareRecoveryCoordinator? = null,
    ) : ViewModelProvider.Factory {

        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(V31ViewModel::class.java)) {
                "This factory only makes the view model of the v3.1 workflow."
            }
            return V31ViewModel(workflow, repository, taskId, transitionBoundary, credentialRecovery) as T
        }
    }
}
