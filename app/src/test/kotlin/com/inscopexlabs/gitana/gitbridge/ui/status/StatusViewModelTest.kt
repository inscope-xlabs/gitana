package com.inscopexlabs.gitana.gitbridge.ui.status

import com.inscopexlabs.gitana.gitbridge.service.HealthState
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusViewModelTest {

    @Test
    fun `exposes injected health stream and delegates start and stop actions`() {
        val health = MutableStateFlow(ServiceHealth())
        val calls = mutableListOf<String>()
        val control = object : ServiceControl {
            override fun start() {
                calls += "start"
                health.value = ServiceHealth(
                    serviceRunning = true,
                    localHttp = HealthState.HEALTHY,
                    localAddresses = listOf("127.0.0.1"),
                    localPort = 49155,
                    relay = HealthState.STOPPED,
                    relayDetail = "Disabled",
                )
            }

            override fun stop() {
                calls += "stop"
                health.value = ServiceHealth()
            }
        }

        val vm = StatusViewModel(health, control)
        assertEquals(false, vm.health.value.serviceRunning)

        vm.startService()
        assertEquals(listOf("start"), calls)
        assertEquals(true, vm.health.value.serviceRunning)
        assertEquals(HealthState.HEALTHY, vm.health.value.localHttp)

        vm.stopService()
        assertEquals(listOf("start", "stop"), calls)
        assertEquals(false, vm.health.value.serviceRunning)
    }
}
