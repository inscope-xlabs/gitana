package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A crash during startup is recorded and still passed on; a later crash is left alone. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class StartupCrashRecorderTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val original = Thread.getDefaultUncaughtExceptionHandler()
    private val seen = mutableListOf<Throwable>()

    @Before
    fun setUp() {
        BootGuard.resetForTesting()
        BootGuard.clear(context)
        Thread.setDefaultUncaughtExceptionHandler { _, throwable -> seen += throwable }
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original)
        BootGuard.resetForTesting()
        BootGuard.clear(context)
    }

    @Test
    fun aCrashBeforeStartupEndsIsRecordedAndPassedOn() {
        StartupCrashRecorder.install(context)
        val crash = IllegalStateException("startup crash")

        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), crash)

        val failure = BootGuard.currentFailure(context)!!
        assertEquals("startup crash", failure.message)
        assertTrue(failure.stage.startsWith("uncaught exception on thread"))
        assertEquals(listOf<Throwable>(crash), seen)
    }

    @Test
    fun aCrashAfterStartupEndedIsPassedOnButNotRecorded() {
        StartupCrashRecorder.install(context)
        BootGuard.markBootComplete()
        val crash = RuntimeException("later crash")

        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), crash)

        assertFalse(BootGuard.hasFailure(context))
        assertEquals(listOf<Throwable>(crash), seen)
    }

    @Test
    fun installingTwiceDoesNotWrapTheRecorderAgain() {
        StartupCrashRecorder.install(context)
        val first = Thread.getDefaultUncaughtExceptionHandler()

        StartupCrashRecorder.install(context)

        assertSame(first, Thread.getDefaultUncaughtExceptionHandler())
        first!!.uncaughtException(Thread.currentThread(), RuntimeException("once"))
        assertEquals(1, seen.size)
    }
}
