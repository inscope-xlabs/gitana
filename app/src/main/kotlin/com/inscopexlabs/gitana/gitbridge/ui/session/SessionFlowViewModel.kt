package com.inscopexlabs.gitana.gitbridge.ui.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Summary of a recorded E9 channel qualification available to bind to a relay session. */
data class QualifiedChannelRef(
    val applicationId: String,
    val plan: String,
    val mode: String,
    val tier: String,
    val agentContentEnabled: Boolean,
)

/** What the operator types to define a task. Everything else on the contract is fixed by the app. */
data class TaskEntry(
    val taskId: String,
    val repository: String,
    val title: String,
    val objective: String,
    /** True when the agent will reach this session through the relay instead of this device. */
    val overRelay: Boolean = false,
    /** Optional E9 chat channel bound for relay sessions; null keeps write_file disabled. */
    val channel: QualifiedChannelRef? = null,
)

/** The plan the operator reviews. It is a display copy; approval is made against [digest]. */
data class PlanView(
    val taskId: String,
    val repository: String,
    val baseBranch: String,
    val taskBranch: String,
    val taskDirectory: String,
    val operations: List<String>,
    val readablePaths: List<String>,
    val lifetimeSeconds: Long,
    val digest: String,
    val overRelay: Boolean = false,
    val channel: QualifiedChannelRef? = null,
)

/** A branch created and a task file committed, shown as bootstrap status. */
data class BootstrapView(val taskBranch: String, val taskCommitSha: String)

/**
 * The credential to hand to the agent. It is a secret, so it is held here only until the operator
 * copies it, and it never appears in a string representation.
 */
class HandoverView(val sessionId: String, val handover: String, val expiresAtMillis: Long) {
    override fun toString(): String = "HandoverView(sessionId=$sessionId, <redacted>)"
}

data class SessionStateView(
    val sessionId: String,
    val state: String,
    val expiresAtMillis: Long,
    val pairingChallenge: String?,
    val terminal: Boolean,
    val taskId: String = "",
    val repository: String = "",
)

sealed class FlowResult<out T> {
    data class Ok<T>(val value: T) : FlowResult<T>()
    data class Failed(val message: String) : FlowResult<Nothing>()
}

/** Everything the session screens need from the bridge, behind one seam so it can be faked. */
interface SessionFlowPort {
    suspend fun submitTask(entry: TaskEntry): FlowResult<String>
    suspend fun availableChannels(): List<QualifiedChannelRef> = emptyList()
    suspend fun draftPlan(taskId: String, overRelay: Boolean): FlowResult<PlanView>
    suspend fun draftPlan(taskId: String, overRelay: Boolean, channel: QualifiedChannelRef?): FlowResult<PlanView> =
        draftPlan(taskId, overRelay)
    suspend fun approvePlan(taskId: String, digest: String): FlowResult<PlanView>
    suspend fun discardPlan(taskId: String): FlowResult<Unit>
    suspend fun bootstrap(taskId: String): FlowResult<BootstrapView>
    suspend fun startSession(taskId: String): FlowResult<HandoverView>

    /** The session that is still open on this device, or null. It carries no credential. */
    suspend fun openSession(): FlowResult<SessionStateView?>
    suspend fun sessionState(sessionId: String): FlowResult<SessionStateView>
    suspend fun confirmPairing(sessionId: String): FlowResult<SessionStateView>
    suspend fun pause(sessionId: String): FlowResult<SessionStateView>
    suspend fun resume(sessionId: String): FlowResult<SessionStateView>
    suspend fun revoke(sessionId: String): FlowResult<SessionStateView>
}

enum class SessionStage { ENTRY, PLAN_REVIEW, SESSION }

data class SessionFlowUiState(
    val stage: SessionStage = SessionStage.ENTRY,
    val availableChannels: List<QualifiedChannelRef> = emptyList(),
    val plan: PlanView? = null,
    val planApproved: Boolean = false,
    val bootstrap: BootstrapView? = null,
    val bootstrapStatus: String? = null,
    val handover: HandoverView? = null,
    val session: SessionStateView? = null,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Task entry, plan review and approval, bootstrap status, pairing, pause and revoke (plan task F5).
 *
 * Standard 1 – Stage 1: walks one task from entry to a paired session, one step at a time.
 * Standard 1 – Stage 2: holds no session logic; every step is a call to [SessionFlowPort].
 * Standard 1 – Stage 3: a refused step leaves the stage where it was and shows the reason. The
 *                       handover secret is cleared when the operator has copied it and when the
 *                       session ends. A session that outlived its screen is shown again, so it can
 *                       always be paused or revoked; its handover is never shown twice.
 */
class SessionFlowViewModel(private val port: SessionFlowPort) : ViewModel() {

    private val _uiState = MutableStateFlow(SessionFlowUiState())
    val uiState: StateFlow<SessionFlowUiState> = _uiState.asStateFlow()

    init {
        launchBusy {
            loadAvailableChannels()
            showOpenSession()
        }
    }

    fun refreshChannels() {
        viewModelScope.launch {
            runCatching { port.availableChannels() }
                .onSuccess { channels -> _uiState.update { it.copy(availableChannels = channels) } }
        }
    }

    private suspend fun loadAvailableChannels() {
        runCatching { port.availableChannels() }
            .onSuccess { channels -> _uiState.update { it.copy(availableChannels = channels) } }
    }

    fun submitTask(entry: TaskEntry) = launchBusy {
        // Asked again here in case the first look failed: only one session may be open.
        if (showOpenSession()) return@launchBusy
        val selectedChannel = if (entry.overRelay) entry.channel else null
        when (val submitted = port.submitTask(entry)) {
            is FlowResult.Failed -> fail(submitted.message)
            is FlowResult.Ok -> when (val drafted = port.draftPlan(submitted.value, entry.overRelay, selectedChannel)) {
                is FlowResult.Failed -> fail(drafted.message)
                is FlowResult.Ok -> _uiState.update {
                    it.copy(
                        stage = SessionStage.PLAN_REVIEW,
                        plan = drafted.value,
                        planApproved = false,
                        errorMessage = null,
                        statusMessage = null,
                    )
                }
            }
        }
    }

    /** Approves the plan on screen, then bootstraps and starts the session. */
    fun approvePlanAndStart() = launchBusy {
        val plan = _uiState.value.plan ?: return@launchBusy fail("There is no plan to approve.")
        when (val approved = port.approvePlan(plan.taskId, plan.digest)) {
            is FlowResult.Failed -> return@launchBusy fail(approved.message)
            is FlowResult.Ok -> _uiState.update {
                it.copy(plan = approved.value, planApproved = true, bootstrapStatus = "Creating the task branch", errorMessage = null)
            }
        }
        when (val boot = port.bootstrap(plan.taskId)) {
            is FlowResult.Failed -> return@launchBusy fail(boot.message)
            is FlowResult.Ok -> _uiState.update { it.copy(bootstrap = boot.value, bootstrapStatus = "Task branch ready") }
        }
        when (val started = port.startSession(plan.taskId)) {
            is FlowResult.Failed -> fail(started.message)
            is FlowResult.Ok -> when (val state = port.sessionState(started.value.sessionId)) {
                is FlowResult.Failed -> fail(state.message)
                is FlowResult.Ok -> _uiState.update {
                    it.copy(
                        stage = SessionStage.SESSION,
                        handover = started.value,
                        session = state.value,
                        bootstrapStatus = "Session started",
                    )
                }
            }
        }
    }

    /** Throws the plan away and returns to task entry. */
    fun rejectPlan() = launchBusy {
        val plan = _uiState.value.plan
        if (plan != null) {
            val discarded = port.discardPlan(plan.taskId)
            if (discarded is FlowResult.Failed) return@launchBusy fail(discarded.message)
        }
        val channels = runCatching { port.availableChannels() }.getOrDefault(_uiState.value.availableChannels)
        _uiState.value = SessionFlowUiState(
            availableChannels = channels,
            statusMessage = "Plan discarded.",
        )
    }

    fun refreshSession() = sessionStep { port.sessionState(it) }
    fun confirmPairing() = sessionStep { port.confirmPairing(it) }
    fun pause() = sessionStep { port.pause(it) }
    fun resume() = sessionStep { port.resume(it) }
    fun revoke() = sessionStep { port.revoke(it) }

    /** Called after the operator has copied the handover, so the secret leaves memory. */
    fun handoverCopied() {
        _uiState.update { it.copy(handover = null, statusMessage = "Copied. The handover is no longer held by the app.") }
    }

    /** Leaves a finished session and returns to task entry. */
    fun startOver() {
        val channels = _uiState.value.availableChannels
        _uiState.value = SessionFlowUiState(availableChannels = channels)
        refreshChannels()
    }

    /** True when there is nothing more to do here: an open session is on screen, or the look failed. */
    private suspend fun showOpenSession(): Boolean =
        when (val found = port.openSession()) {
            is FlowResult.Failed -> {
                fail(found.message)
                true
            }
            is FlowResult.Ok -> found.value?.let { open ->
                _uiState.update {
                    it.copy(
                        stage = SessionStage.SESSION,
                        session = open,
                        statusMessage = RECOVERED_MESSAGE,
                        errorMessage = null,
                    )
                }
                true
            } ?: false
        }

    private fun sessionStep(call: suspend (String) -> FlowResult<SessionStateView>) = launchBusy {
        val id = _uiState.value.session?.sessionId ?: return@launchBusy fail("There is no session.")
        when (val result = call(id)) {
            is FlowResult.Failed -> fail(result.message)
            is FlowResult.Ok -> _uiState.update {
                it.copy(
                    session = result.value,
                    handover = if (result.value.terminal) null else it.handover,
                    errorMessage = null,
                )
            }
        }
    }

    private fun fail(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                fail("The step failed: ${e::class.simpleName}")
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    companion object {
        const val RECOVERED_MESSAGE: String =
            "This session is still open. Its handover cannot be shown again: if you did not copy it, revoke the session."
    }
}
