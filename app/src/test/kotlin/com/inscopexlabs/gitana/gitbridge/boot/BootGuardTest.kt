package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The startup failure record: what is stored, what survives, and that nothing here throws. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BootGuardTest {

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
    fun withoutAFailureNothingIsRecorded() {
        assertFalse(BootGuard.hasFailure(context))
        assertNull(BootGuard.currentFailure(context))
    }

    @Test
    fun aFailureIsStoredWithStageMessageStackAndTime() {
        BootGuard.recordFailure(context, "main.graphs", IllegalStateException("graph exploded"))

        val failure = BootGuard.currentFailure(context)
        assertNotNull(failure)
        assertEquals("main.graphs", failure!!.stage)
        assertEquals("graph exploded", failure.message)
        assertTrue(failure.stackTrace.contains("IllegalStateException"))
        assertTrue(failure.timestamp.toLong() > 0L)
        assertTrue(BootGuard.hasFailure(context))
    }

    @Test
    fun aFailureSurvivesTheLossOfTheInMemoryCopy() {
        BootGuard.recordFailure(context, "application.graph", RuntimeException("disk"), synchronous = true)

        // Same as a new process: the in-memory copy is gone, only the preferences file is left.
        BootGuard.resetForTesting()

        assertTrue(BootGuard.hasFailure(context))
        val failure = BootGuard.currentFailure(context)!!
        assertEquals("application.graph", failure.stage)
        assertEquals("disk", failure.message)
    }

    @Test
    fun anExceptionWithoutAMessageIsNamedByItsClass() {
        BootGuard.recordFailure(context, "stage", NullPointerException())

        assertEquals("NullPointerException", BootGuard.currentFailure(context)!!.message)
    }

    @Test
    fun clearRemovesTheRecordFromMemoryAndFromStorage() {
        BootGuard.recordFailure(context, "stage", RuntimeException("x"))

        BootGuard.clear(context)
        BootGuard.resetForTesting()

        assertFalse(BootGuard.hasFailure(context))
        assertNull(BootGuard.currentFailure(context))
    }

    @Test
    fun withoutAContextTheFailureIsKeptInMemoryOnly() {
        BootGuard.recordFailure(null, "stage", RuntimeException("no context"))

        assertTrue(BootGuard.hasFailure(null))
        assertEquals("no context", BootGuard.currentFailure(null)!!.message)
        BootGuard.resetForTesting()
        assertFalse(BootGuard.hasFailure(context))
    }

    @Test
    fun aStageThatFinishesReturnsTrueAndRecordsNothing() {
        var ran = false

        val result = BootGuard.guard(context, "ok.stage") { ran = true }

        assertTrue(result)
        assertTrue(ran)
        assertFalse(BootGuard.hasFailure(context))
    }

    @Test
    fun aStageThatThrowsReturnsFalseAndIsRecorded() {
        val result = BootGuard.guard(context, "bad.stage") { error("stage failed") }

        assertFalse(result)
        val failure = BootGuard.currentFailure(context)!!
        assertEquals("bad.stage", failure.stage)
        assertEquals("stage failed", failure.message)
    }

    @Test
    fun bootCompleteIsFalseUntilMarked() {
        assertFalse(BootGuard.isBootComplete())

        BootGuard.markBootComplete()

        assertTrue(BootGuard.isBootComplete())
    }
}
