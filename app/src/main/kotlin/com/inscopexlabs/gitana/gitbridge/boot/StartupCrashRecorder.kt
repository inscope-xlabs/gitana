package com.inscopexlabs.gitana.gitbridge.boot

import android.content.Context

/**
 * Records an uncaught exception that happens before startup has finished, so that the next launch
 * shows the recovery screen with the stack trace instead of a bare crash.
 *
 * The recorder never swallows the crash: after it has written the record it hands the exception to the
 * handler that was installed before it, so the system still reports the crash as usual. A crash after
 * [BootGuard.markBootComplete] is left alone, because it is not a startup failure.
 */
class StartupCrashRecorder private constructor(
    private val appContext: Context,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            if (!BootGuard.isBootComplete()) {
                BootGuard.recordFailure(
                    context = appContext,
                    stage = "uncaught exception on thread " + thread.name,
                    throwable = throwable,
                    synchronous = true,
                )
            }
        } catch (_: Throwable) {
            // Nothing here may hide the original crash.
        }
        previous?.uncaughtException(thread, throwable)
    }

    companion object {
        /** Installs the recorder once; a second call changes nothing. */
        fun install(context: Context) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current is StartupCrashRecorder) return
            Thread.setDefaultUncaughtExceptionHandler(
                StartupCrashRecorder(context.applicationContext, current),
            )
        }
    }
}
