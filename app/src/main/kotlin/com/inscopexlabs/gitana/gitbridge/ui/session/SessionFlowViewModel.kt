package com.inscopexlabs.gitana.gitbridge.ui.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Summary of a recorded E9 channel qualification available to bind to a relay session. */
data class QualifiedChannelRef(
    val applicationId: String,
    val plan: String,
    val mode: String,
    val tier: String,
    val agentContentEnabled: Boolean,
)

/** What the operator types to define a task. */
data class TaskEntry(
    val taskId: String = "",
    val repository: String = "",
    val title: String = "",
    val objective: String = "",
    /** True when the agent will reach this session through the relay instead of this device. */
    val overRelay: Boolean = false,
    /** Optional E9 chat channel bound for relay sessions; null keeps write_file disabled. */
    val channel: QualifiedChannelRef? = null,
    /** Optional base branch name; blank uses repository default branch. */
    val baseBranch: String = "",
    /** Optional comma-separated readable paths in addition to tasks/<slug>. */
    val readablePathsRaw: String = "",
    /** Operations requested for the session plan (`IR-006`). */
    val allowedOperations: Set<String> = DEFAULT_OPERATIONS,
    /** Primary deliverable title recorded on the task contract. */
    val deliverableTitle: String = "Pull request",
    /** Requested session lifetime in minutes (clamped to 5..120). */
    val lifetimeMinutes: Int = 120,
) {
    companion object {
        val DEFAULT_OPERATIONS: Set<String> = setOf("read_file", "create_branch", "write_file", "create_pull_request")
        val AGENT_SELECTABLE_OPERATIONS: List<String> = listOf(
            "list_branches",
            "read_file",
            "write_file",
            "create_pull_request",
        )
    }
}

/**
 * The plan the operator reviews (`IR-006`). It is a display copy showing all digested
 * parameters; approval is bound strictly to [digest].
 */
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
    val taskRevision: Int = 1,
    val steps: List<String> = emptyList(),
    val maxMutations: Int = 20,
    val maxCommands: Int = 512,
    val maxDraftBytes: Int = 64 * 1024,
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
    data class Failed(val message: String, val isCollision: Boolean = false) : FlowResult<Nothing>()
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
    suspend fun confirmPairing(sessionId: String, candidateCode: String?): FlowResult<SessionStateView> =
        confirmPairing(sessionId)
    suspend fun pause(sessionId: String): FlowResult<SessionStateView>
    suspend fun resume(sessionId: String): FlowResult<SessionStateView>
    suspend fun revoke(sessionId: String): FlowResult<SessionStateView>
}

enum class SessionStage { ENTRY, PLAN_REVIEW, SESSION }

data class SessionFlowUiState(
    val stage: SessionStage = SessionStage.ENTRY,
    val taskDraft: TaskEntry = TaskEntry(),
    val collisionPendingEdit: Boolean = false,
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
 * Standard 2 – Stage 4: port work runs on injected [ioDispatcher] in [viewModelScope], always
 *                       propagating [CancellationException] and keeping [taskDraft] recoverable
 *                       across P2 collision edits.
 */
class SessionFlowViewModel(
    private val port: SessionFlowPort,
    private val ioDispatcher: CoroutineDispatcher? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SessionFlowUiState())
    val uiState: StateFlow<SessionFlowUiState> = _uiState.asStateFlow()

    init {
        launchBusy {
            loadAvailableChannels()
            showOpenSession()
        }
    }

    private suspend fun <T> runPort(block: suspend () -> T): T =
        if (ioDispatcher != null) withContext(ioDispatcher) { block() } else block()

    fun updateTaskDraft(draft: TaskEntry) {
        _uiState.update { it.copy(taskDraft = draft) }
    }

    fun refreshChannels() {
        viewModelScope.launch {
            loadAvailableChannels()
        }
    }

    private suspend fun loadAvailableChannels() {
        val channels = try {
            runPort { port.availableChannels() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        _uiState.update { it.copy(availableChannels = channels) }
    }

    fun submitTask(entry: TaskEntry) = launchBusy {
        _uiState.update { it.copy(taskDraft = entry) }
        // Asked again here in case the first look failed: only one session may be open.
        if (showOpenSession()) return@launchBusy
        val selectedChannel = if (entry.overRelay) entry.channel else null
        when (val submitted = runPort { port.submitTask(entry) }) {
            is FlowResult.Failed -> fail(submitted.message, submitted.isCollision)
            is FlowResult.Ok -> when (
                val drafted = runPort {
                    port.draftPlan(submitted.value, entry.overRelay, selectedChannel)
                }
            ) {
                is FlowResult.Failed -> fail(drafted.message, drafted.isCollision)
                is FlowResult.Ok -> _uiState.update {
                    it.copy(
                        stage = SessionStage.PLAN_REVIEW,
                        plan = drafted.value,
                        planApproved = false,
                        collisionPendingEdit = false,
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
        when (val approved = runPort { port.approvePlan(plan.taskId, plan.digest) }) {
            is FlowResult.Failed -> return@launchBusy fail(approved.message, approved.isCollision)
            is FlowResult.Ok -> _uiState.update {
                it.copy(
                    plan = approved.value,
                    planApproved = true,
                    collisionPendingEdit = false,
                    bootstrapStatus = "Creating the task branch",
                    errorMessage = null,
                )
            }
        }
        when (val boot = runPort { port.bootstrap(plan.taskId) }) {
            is FlowResult.Failed -> return@launchBusy fail(boot.message, boot.isCollision)
            is FlowResult.Ok -> _uiState.update { it.copy(bootstrap = boot.value, bootstrapStatus = "Task branch ready") }
        }
        when (val started = runPort { port.startSession(plan.taskId) }) {
            is FlowResult.Failed -> fail(started.message, started.isCollision)
            is FlowResult.Ok -> when (val state = runPort { port.sessionState(started.value.sessionId) }) {
                is FlowResult.Failed -> fail(state.message, state.isCollision)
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

    /**
     * P2 recovery after a task-directory/branch collision: discards any staged plan but preserves
     * the operator's [SessionFlowUiState.taskDraft] so they can adjust the task id without retyping.
     */
    fun editTaskAfterCollision() = launchBusy {
        val plan = _uiState.value.plan
        if (plan != null) {
            runPort { port.discardPlan(plan.taskId) }
        }
        loadAvailableChannels()
        _uiState.update {
            it.copy(
                stage = SessionStage.ENTRY,
                plan = null,
                planApproved = false,
                bootstrap = null,
                bootstrapStatus = null,
                collisionPendingEdit = true,
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    /** Throws the plan away and returns to a clean task entry form. */
    fun rejectPlan() = launchBusy {
        val plan = _uiState.value.plan
        if (plan != null) {
            val discarded = runPort { port.discardPlan(plan.taskId) }
            if (discarded is FlowResult.Failed) return@launchBusy fail(discarded.message, discarded.isCollision)
        }
        loadAvailableChannels()
        _uiState.update { current ->
            SessionFlowUiState(
                availableChannels = current.availableChannels,
                statusMessage = "Plan discarded.",
            )
        }
    }

    fun refreshSession() = sessionStep { port.sessionState(it) }

    /** Background poll invoked while the session screen is visible; never interrupts user taps. */
    fun refreshSessionQuietly() {
        val current = _uiState.value
        val activeSession = current.session ?: return
        if (current.stage != SessionStage.SESSION || activeSession.terminal || current.isBusy) return
        viewModelScope.launch {
            val result = try {
                runPort { port.sessionState(activeSession.sessionId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            if (result is FlowResult.Ok) {
                _uiState.update { state ->
                    if (state.stage == SessionStage.SESSION && state.session?.sessionId == result.value.sessionId) {
                        state.copy(
                            session = result.value,
                            handover = if (result.value.terminal) null else state.handover,
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun confirmPairing(candidateCode: String? = null) = sessionStep { id ->
        val trimmed = candidateCode?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed != null) {
            port.confirmPairing(id, trimmed)
        } else {
            port.confirmPairing(id)
        }
    }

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
        when (val found = runPort { port.openSession() }) {
            is FlowResult.Failed -> {
                fail(found.message, found.isCollision)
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
        when (val result = runPort { call(id) }) {
            is FlowResult.Failed -> fail(result.message, result.isCollision)
            is FlowResult.Ok -> _uiState.update {
                it.copy(
                    session = result.value,
                    handover = if (result.value.terminal) null else it.handover,
                    errorMessage = null,
                )
            }
        }
    }

    private fun fail(message: String, isCollision: Boolean = false) {
        _uiState.update { it.copy(errorMessage = message, collisionPendingEdit = isCollision) }
    }

    private fun launchBusy(block: suspend () -> Unit) {
        if (_uiState.value.isBusy) return
        _uiState.update { it.copy(isBusy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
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
