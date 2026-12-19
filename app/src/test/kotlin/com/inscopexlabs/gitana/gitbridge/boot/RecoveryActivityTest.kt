package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/** The recovery screen: it shows the record, copies a report, and restarts after clearing the record. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class RecoveryActivityTest {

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
    fun theScreenShowsStageMessageStackAndDeviceDetails() {
        BootGuard.recordFailure(context, "main.graphs", IllegalStateException("graph exploded"))

        val activity = Robolectric.buildActivity(RecoveryActivity::class.java).setup().get()

        assertEquals("main.graphs", activity.findViewById<TextView>(R.id.tvStage).text.toString())
        assertEquals("graph exploded", activity.findViewById<TextView>(R.id.tvMessage).text.toString())
        assertTrue(activity.findViewById<TextView>(R.id.tvStackTrace).text.contains("IllegalStateException"))
        val metadata = activity.findViewById<TextView>(R.id.tvMetadata).text.toString()
        assertTrue(metadata, metadata.contains("App Version:") && metadata.contains("Android OS:"))
    }

    @Test
    fun withoutARecordTheScreenSaysSo() {
        val activity = Robolectric.buildActivity(RecoveryActivity::class.java).setup().get()

        assertEquals(
            activity.getString(R.string.recovery_unknown_stage),
            activity.findViewById<TextView>(R.id.tvStage).text.toString(),
        )
        assertEquals(
            activity.getString(R.string.recovery_unknown_message),
            activity.findViewById<TextView>(R.id.tvMessage).text.toString(),
        )
    }

    @Test
    fun copyPutsTheWholeReportOnTheClipboard() {
        BootGuard.recordFailure(context, "main.graphs", IllegalStateException("graph exploded"))
        val activity = Robolectric.buildActivity(RecoveryActivity::class.java).setup().get()

        activity.findViewById<Button>(R.id.btnCopy).performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(text.startsWith("=== GITANA STARTUP FAILURE REPORT ==="))
        assertTrue(text.contains("Stage: main.graphs"))
        assertTrue(text.contains("Message: graph exploded"))
        assertTrue(text.contains("=== Stack Trace ==="))
    }

    @Test
    fun restartClearsTheRecordAndClosesTheScreen() {
        BootGuard.recordFailure(context, "main.graphs", IllegalStateException("graph exploded"))
        val activity = Robolectric.buildActivity(RecoveryActivity::class.java).setup().get()

        activity.findViewById<Button>(R.id.btnRetry).performClick()

        assertFalse(BootGuard.hasFailure(context))
        assertTrue(activity.isFinishing)
    }
}
