package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The redirect to the recovery screen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BootRouteTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        BootGuard.resetForTesting()
        BootGuard.clear(context)
    }

    @After
    fun tearDown() {
        BootGuard.resetForTesting()
        BootGuard.clear(context)
    }

    @Test
    fun withoutAFailureTheActivityStaysWhereItIs() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()

        val redirected = BootRoute.redirectIfNeeded(activity)

        assertFalse(redirected)
        assertFalse(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun withAFailureTheRecoveryScreenOpensAndTheActivityFinishes() {
        BootGuard.recordFailure(context, "main.graphs", RuntimeException("boom"))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()

        val redirected = BootRoute.redirectIfNeeded(activity)

        assertTrue(redirected)
        assertTrue(activity.isFinishing)
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(RecoveryActivity::class.java.name, started.component?.className)
    }
}
