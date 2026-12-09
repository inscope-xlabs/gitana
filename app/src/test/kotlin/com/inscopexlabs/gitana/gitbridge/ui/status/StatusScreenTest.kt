package com.inscopexlabs.gitana.gitbridge.ui.status

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.service.HealthState
import com.inscopexlabs.gitana.gitbridge.service.ServiceHealth
import com.inscopexlabs.gitana.gitbridge.ui.theme.BridgeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class StatusScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `renders separate local and relay health, network state, error banner, and toggles start stop actions`() {
        val health = MutableStateFlow(ServiceHealth())
        var starts = 0
        var stops = 0
        val vm = StatusViewModel(
            health = health,
            control = object : ServiceControl {
                override fun start() { starts++ }
                override fun stop() { stops++ }
            },
        )

        composeRule.setContent {
            BridgeTheme {
                StatusScreen(viewModel = vm)
            }
        }

        composeRule.onNodeWithTag("status_start_button").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("status_stop_button").assertIsNotEnabled()
        assertEquals(1, starts)

        health.value = ServiceHealth(
            serviceRunning = true,
            localHttp = HealthState.HEALTHY,
            localAddresses = listOf("127.0.0.1", "::1"),
            localPort = 49155,
            relay = HealthState.FAILED,
            relayDetail = "Relay offline",
            networkAvailable = true,
            networkValidated = true,
            networkTransport = "Wi-Fi",
            lastError = "Relay connection refused",
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("status_local").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Local HTTP: HEALTHY").assertIsDisplayed()
        composeRule.onNodeWithTag("status_relay").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Relay: FAILED (Relay offline)").assertIsDisplayed()
        composeRule.onNodeWithTag("status_network").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Network: Wi-Fi (validated)").assertIsDisplayed()
        composeRule.onNodeWithTag("status_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("status_start_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("status_stop_button").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, stops)
    }
}
