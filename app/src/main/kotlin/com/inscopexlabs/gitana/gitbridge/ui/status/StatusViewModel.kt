package com.inscopexlabs.gitana.gitbridge.ui.status

import androidx.lifecycle.ViewModel
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import kotlinx.coroutines.flow.StateFlow

/** Starts and stops the foreground service that keeps the loopback and relay listeners alive. */
interface ServiceControl {
    fun start()
    fun stop()
}

/**
 * Shows the health of the two paths and lets the operator start or stop the service (plan task F5).
 *
 * Standard 1 – Stage 1: exposes the service's health and the two actions.
 * Standard 1 – Stage 2: the health is the controller's own flow, so the screen cannot disagree with it.
 * Standard 1 – Stage 3: local and relay health stay separate states; a relay fault is never shown as a
 *                       local fault (RTB-53).
 */
class StatusViewModel(
    val health: StateFlow<ServiceHealth>,
    private val control: ServiceControl,
) : ViewModel() {
    fun startService() = control.start()
    fun stopService() = control.stop()
}
