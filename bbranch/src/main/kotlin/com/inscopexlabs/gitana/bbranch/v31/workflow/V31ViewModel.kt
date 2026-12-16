package com.inscopexlabs.gitana.bbranch.v31.workflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.inscopexlabs.gitana.bbranch.model.RepositoryRef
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
)

/**
 * The view model of the v3.1 workflow of one task.
 *
 * The view model runs one action at a time, shows its result, and reloads the projection
 * afterwards. It holds no fact of the workflow: whatever a screen shows comes from
 * [V31Workflow.view].
 *
 * @param workflow the workflow of the task.
 * @param repository the repository of the task.
 * @param taskId the identifier of the task.
 */
class V31ViewModel(
    private val workflow: V31Workflow,
    private val repository: RepositoryRef,
    private val taskId: String,
) : ViewModel() {

    private val _state = MutableStateFlow(V31UiState(task = V31TaskView.empty(taskId)))

    /** The state of the screen. */
    val state: StateFlow<V31UiState> = _state.asStateFlow()

    init {
        refresh()
    }

    /** Reloads the projection of the task. */
    fun refresh() {
        viewModelScope.launch {
            val task = try {
                workflow.view(taskId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(lastResult = failure(error))
                return@launch
            }
            _state.value = _state.value.copy(task = task)
        }
    }

    /** Freezes the task from the contract and the dossier files that the operator prepared. */
    fun freeze(contractText: String, files: Map<String, ByteArray>, token: String) =
        act { workflow.freeze(repository, contractText, files, token) }

    /** Issues a response to an agent. */
    fun issueResponse(agentId: String, assignmentId: String) =
        act { workflow.issueResponse(repository, taskId, agentId, assignmentId) }

    /** Submits what an agent handed over. */
    fun submitResponse(responseId: String, files: Map<String, ByteArray>, agentVerified: Boolean = false) =
        act { workflow.submitResponse(repository, taskId, responseId, files, agentVerified) }

    /** Accepts a validated response as an authenticated operator. */
    fun acceptResponse(responseId: String, token: String, reason: String? = null) =
        act { workflow.signOff(taskId, responseId, token, SignOffDecision.ACCEPT, reason) }

    /** Rejects a validated response as an authenticated operator. */
    fun rejectResponse(responseId: String, token: String, reason: String) =
        act { workflow.signOff(taskId, responseId, token, SignOffDecision.REJECT, reason) }

    /** Moves the accepted work of a response into the task branch. */
    fun transfer(responseId: String) =
        act { workflow.transfer(repository, taskId, responseId) }

    /** Builds the delivery and opens the pull request. */
    fun deliver(targetBranch: String = "main") =
        act { workflow.deliver(repository, taskId, targetBranch) }

    /** Authorizes a rebuild of the delivery on the new head of the target branch. */
    fun authorizeRebuild(newBaseSha: String, token: String, reason: String) =
        act { workflow.authorizeRebuild(taskId, newBaseSha, token, reason) }

    /** Clears the result that the screen shows. */
    /** Adds the owner of [token] as an operator; [grantorToken] is the token of an existing signer. */
    fun registerOperator(token: String, grantorToken: String? = null) =
        act { workflow.grantOperator(token, grantorToken) }

    fun dismissResult() {
        _state.value = _state.value.copy(lastResult = null)
    }

    private fun act(action: suspend () -> V31ActionResult) {
        if (_state.value.busy) {
            return
        }
        _state.value = _state.value.copy(busy = true, lastResult = null)
        viewModelScope.launch {
            val result = try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure(error)
            }
            val task = try {
                workflow.view(taskId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value.task
            }
            _state.value = V31UiState(task = task, busy = false, lastResult = result)
        }
    }

    private fun failure(error: Exception): V31ActionResult =
        V31ActionResult.refused(error.message ?: (error::class.simpleName ?: "The action failed."))

    /** Creates the view model of a task. */
    class Factory(
        private val workflow: V31Workflow,
        private val repository: RepositoryRef,
        private val taskId: String,
    ) : ViewModelProvider.Factory {

        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(V31ViewModel::class.java)) {
                "This factory only makes the view model of the v3.1 workflow."
            }
            return V31ViewModel(workflow, repository, taskId) as T
        }
    }
}
