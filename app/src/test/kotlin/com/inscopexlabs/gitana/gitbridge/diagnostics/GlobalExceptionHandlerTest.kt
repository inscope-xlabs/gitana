package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.inscopexlabs.gitana.gitbridge.boot.BootGuard
import java.io.File
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The handler reports, stores and shows a crash without ever keeping a credential. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class GlobalExceptionHandlerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val original = Thread.getDefaultUncaughtExceptionHandler()
    private val token = "ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8"
    private var originalFlags = 0

    @Before
    fun setUp() {
        originalFlags = context.applicationInfo.flags
        BootGuard.resetForTesting()
        File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE).delete()
        File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE + ".1").delete()
    }

    @After
    fun tearDown() {
        context.applicationInfo.flags = originalFlags
        Thread.setDefaultUncaughtExceptionHandler(original)
    }

    private fun handler(debug: Boolean, base: Context = context): GlobalExceptionHandler {
        val flags = context.applicationInfo.flags
        context.applicationInfo.flags =
            if (debug) flags or ApplicationInfo.FLAG_DEBUGGABLE else flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        return GlobalExceptionHandler(base).also { it.processTerminator = {} }
    }

    @Test
    fun theReportNamesTheCrashAndWhetherStartupFinished() {
        val h = handler(debug = true)
        val report = h.buildCrashReport(Thread.currentThread(), IllegalStateException("graph exploded"), "GITANA-ABC")

        assertTrue(report.contains("GITANA CRASH REPORT"))
        assertTrue(report.contains("Reference Code : GITANA-ABC"))
        assertTrue(report.contains("java.lang.IllegalStateException"))
        assertTrue(report.contains("graph exploded"))
        assertTrue(report.contains("Startup Done   : false"))
        BootGuard.markBootComplete()
        assertTrue(h.buildCrashReport(Thread.currentThread(), RuntimeException("x"), "R").contains("Startup Done   : true"))
    }

    @Test
    fun referenceCodesCarryTheGitanaPrefix() {
        assertTrue(handler(true).generateReferenceCode().startsWith("GITANA-"))
    }

    @Test
    fun aTokenInTheMessageOrACauseNeverReachesTheReport() {
        val boom = RuntimeException("outer failed", IllegalArgumentException("401 for token=$token"))
        val report = handler(true).buildCrashReport(Thread.currentThread(), boom, "GITANA-T")

        assertFalse(report, report.contains(token))
        assertTrue(report.contains("outer failed"))
    }

    @Test
    fun crashLogsAreRotatedAtTheSizeLimit() {
        val h = handler(true)
        val file = File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE)
        RandomAccessFile(file, "rw").use { it.setLength(GlobalExceptionHandler.MAX_LOG_SIZE) }

        h.writeCrashLog("fresh report\n")

        val rotated = File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE + ".1")
        assertTrue(rotated.exists())
        assertEquals(GlobalExceptionHandler.MAX_LOG_SIZE, rotated.length())
        assertEquals("fresh report\n", file.readText())
    }

    @Test
    fun crashLogsAreAppendedBelowTheLimit() {
        val h = handler(true)
        h.writeCrashLog("one\n")
        h.writeCrashLog("two\n")

        assertEquals("one\ntwo\n", File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE).readText())
    }

    @Test
    fun theLogFileIsRedactedEvenWhenGivenARawReport() {
        handler(true).writeCrashLog("failed with token=$token\n")

        val text = File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE).readText()
        assertFalse(text.contains(token))
    }

    @Test
    fun aDebugCrashShowsTheCrashScreenWithARedactedStackTrace() {
        val seen = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, t -> seen += t }
        var terminated = false
        val h = handler(debug = true).also { it.processTerminator = { terminated = true } }

        h.uncaughtException(Thread.currentThread(), RuntimeException("failed with token=$token"))

        val started = shadowOf(context as Application).nextStartedActivity
        assertNotNull(started)
        assertEquals(CrashActivity::class.java.name, started.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        val everything = listOf(
            CrashActivity.EXTRA_MESSAGE, CrashActivity.EXTRA_STACK_TRACE, CrashActivity.EXTRA_FULL_REPORT,
        ).joinToString("\n") { started.getStringExtra(it).orEmpty() }
        assertFalse(everything.contains(token))
        assertEquals("java.lang.RuntimeException", started.getStringExtra(CrashActivity.EXTRA_EXCEPTION_TYPE))
        assertTrue(terminated)
        assertTrue("the previous handler must not also run", seen.isEmpty())
        assertTrue(File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE).exists())
    }

    @Test
    fun aReleaseCrashShowsOnlyTheReferenceCodeScreen() {
        val h = handler(debug = false)

        h.uncaughtException(Thread.currentThread(), RuntimeException("secret detail token=$token"))

        val started = shadowOf(context as Application).nextStartedActivity
        assertEquals(UserFacingErrorActivity::class.java.name, started.component?.className)
        val code = started.getStringExtra(UserFacingErrorActivity.EXTRA_REFERENCE_CODE)
        assertTrue(code, code!!.startsWith("GITANA-"))
        assertFalse(started.hasExtra(CrashActivity.EXTRA_STACK_TRACE))
        assertFalse(started.getStringExtra(UserFacingErrorActivity.EXTRA_FULL_REPORT)!!.contains(token))
        assertTrue(File(context.filesDir, GlobalExceptionHandler.CRASH_LOG_FILE).readText().contains(code))
    }

    @Test
    fun whenNoErrorScreenCanStartTheCrashGoesToThePreviousHandler() {
        val seen = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, t -> seen += t }
        val refusing = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun startActivity(intent: Intent?) = throw IllegalStateException("cannot start")
        }
        val h = handler(debug = true, base = refusing)
        var terminated = false
        h.processTerminator = { terminated = true }
        val crash = RuntimeException("boom")

        h.uncaughtException(Thread.currentThread(), crash)

        assertEquals(listOf<Throwable>(crash), seen)
        assertTrue(terminated)
    }

    @Test
    fun installingTwiceKeepsASingleHandler() {
        Thread.setDefaultUncaughtExceptionHandler(null)

        GlobalExceptionHandler.install(context)
        val first = Thread.getDefaultUncaughtExceptionHandler()
        GlobalExceptionHandler.install(context)

        assertTrue(first is GlobalExceptionHandler)
        assertSame(first, Thread.getDefaultUncaughtExceptionHandler())
    }
}
