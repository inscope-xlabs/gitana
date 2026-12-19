package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The two error screens show what they are given, and the copy, restart and share buttons work. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class ErrorActivitiesTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun crashIntent() = Intent(context, CrashActivity::class.java)
        .putExtra(CrashActivity.EXTRA_EXCEPTION_TYPE, "java.lang.IllegalStateException")
        .putExtra(CrashActivity.EXTRA_MESSAGE, "graph exploded")
        .putExtra(CrashActivity.EXTRA_METADATA, "Model: Pixel")
        .putExtra(CrashActivity.EXTRA_STACK_TRACE, "at Foo.bar(Foo.kt:1)")
        .putExtra(CrashActivity.EXTRA_FULL_REPORT, "FULL REPORT TEXT")

    private fun errorIntent() = Intent(context, UserFacingErrorActivity::class.java)
        .putExtra(UserFacingErrorActivity.EXTRA_REFERENCE_CODE, "GITANA-XYZ")
        .putExtra(UserFacingErrorActivity.EXTRA_FULL_REPORT, "FULL REPORT TEXT")

    @Test
    fun theCrashScreenShowsTheExtras() {
        val a = Robolectric.buildActivity(CrashActivity::class.java, crashIntent()).setup().get()

        assertEquals("java.lang.IllegalStateException", a.findViewById<TextView>(R.id.tvExceptionType).text.toString())
        assertEquals("graph exploded", a.findViewById<TextView>(R.id.tvMessage).text.toString())
        assertEquals("Model: Pixel", a.findViewById<TextView>(R.id.tvMetadata).text.toString())
        assertEquals("at Foo.bar(Foo.kt:1)", a.findViewById<TextView>(R.id.tvStackTrace).text.toString())
    }

    @Test
    fun theCrashScreenFallsBackWhenTheExtrasAreMissing() {
        val a = Robolectric.buildActivity(CrashActivity::class.java).setup().get()

        assertEquals(a.getString(R.string.crash_unknown_type), a.findViewById<TextView>(R.id.tvExceptionType).text.toString())
        assertEquals(a.getString(R.string.crash_unknown_message), a.findViewById<TextView>(R.id.tvMessage).text.toString())
    }

    @Test
    fun theCrashScreenCopiesTheFullReport() {
        val a = Robolectric.buildActivity(CrashActivity::class.java, crashIntent()).setup().get()

        a.findViewById<Button>(R.id.btnCopy).performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("FULL REPORT TEXT", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun theCrashScreenRestartsByClosingItself() {
        val a = Robolectric.buildActivity(CrashActivity::class.java, crashIntent()).setup().get()

        a.findViewById<Button>(R.id.btnRestart).performClick()

        assertTrue(a.isFinishing)
    }

    @Test
    fun theErrorScreenRestartsByClosingItself() {
        val a = Robolectric.buildActivity(UserFacingErrorActivity::class.java, errorIntent()).setup().get()

        a.findViewById<Button>(R.id.btnErrorRestart).performClick()

        assertTrue(a.isFinishing)
    }

    @Test
    fun theErrorScreenShowsOnlyTheReferenceCode() {
        val a = Robolectric.buildActivity(UserFacingErrorActivity::class.java, errorIntent()).setup().get()

        assertEquals(
            a.getString(R.string.error_reference_format, "GITANA-XYZ"),
            a.findViewById<TextView>(R.id.tvReferenceCode).text.toString(),
        )
    }

    @Test
    fun theErrorScreenFallsBackToAnUnknownReference() {
        val a = Robolectric.buildActivity(UserFacingErrorActivity::class.java).setup().get()

        assertTrue(a.findViewById<TextView>(R.id.tvReferenceCode).text.toString().contains("GITANA-UNKNOWN"))
    }

    @Test
    fun sharingIsExplicitAndCarriesTheReferenceAndTheReport() {
        val a = Robolectric.buildActivity(UserFacingErrorActivity::class.java, errorIntent()).setup().get()
        assertNull(shadowOf(a).nextStartedActivity)

        a.findViewById<Button>(R.id.btnErrorShare).performClick()

        val chooser = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        val body = send.getStringExtra(Intent.EXTRA_TEXT)!!
        assertTrue(body.contains("GITANA-XYZ"))
        assertTrue(body.contains("FULL REPORT TEXT"))
        assertTrue(send.getStringExtra(Intent.EXTRA_SUBJECT)!!.contains("GITANA-XYZ"))
        assertFalse(body.contains("ABX") || body.contains("XTOOLS"))
    }
}
