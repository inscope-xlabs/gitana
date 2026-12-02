// bridge/core/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/core/session/SessionEndListener.kt
package com.inscopexlabs.gitana.gitbridge.core.session

import com.inscopexlabs.gitana.gitbridge.core.application.BridgeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Standard 1 – Stage 1: told once when a session stops accepting agent requests, because it was
 *                       completed, expired, revoked or suspended (plan task S6).
 * Standard 1 – Stage 2: an interface, so [SessionService] depends on no draft, link or request
 *                       type. Implementations here cover drafts, links and requests.
 * Standard 1 – Stage 3: the session is already unusable when this is called, so a listener that
 *                       fails or is late cannot let a request through. [SessionService] catches
 *                       a failing listener and reports the cleanup as incomplete.
 *
 * Called without suspending, on the thread that changed the session. A listener that needs to
 * suspend must hand the work to a scope it owns.
 */
fun interface SessionEndListener {
    /** [session] is the ended session: [SessionState.terminal], or [SessionState.SUSPENDED]. */
    fun sessionEnded(session: Session)
}

/** Drops the session's draft and command counters (XGN-07). Content is discarded, never kept. */
class DraftDropListener(private val drafts: DraftCommandService) : SessionEndListener {
    override fun sessionEnded(session: Session) = drafts.dropSession(session.id)
}

/**
 * Revokes the session's relay links when it ends for good. A suspended session keeps them, so
 * that resuming does not need a new link; a suspended session's links are still refused,
 * because [SessionService.resolve] admits only an active session.
 */
class CapabilityRevokeListener(private val capabilities: CapabilityRegistry) : SessionEndListener {
    override fun sessionEnded(session: Session) {
        if (session.state.terminal) capabilities.revokeSession(session.id)
    }
}

/**
 * Cancels the session's requests that have not been dispatched. A dispatched request is left to
 * finish and be reconciled, never recalled (`RTB-D20`). The work runs in [scope], which the
 * composition root owns; the session is already unusable, so the cancellation is not what
 * stops those requests.
 */
class UndispatchedRequestCanceller(
    private val bridge: BridgeService,
    private val scope: CoroutineScope,
) : SessionEndListener {
    override fun sessionEnded(session: Session) {
        scope.launch {
            try {
                bridge.cancelUndispatched(session.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Each such request still refuses at its next check, so nothing is dispatched.
            }
        }
    }
}
