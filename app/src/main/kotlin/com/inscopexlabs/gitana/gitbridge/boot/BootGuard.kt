package com.inscopexlabs.gitana.gitbridge.boot

import android.content.Context
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Remembers a startup failure so that the next launch can show the recovery screen instead of
 * crashing again.
 *
 * Nothing in here may throw: this is the code that runs when the app is already in trouble, so every
 * operation degrades to a default value instead. The failure is kept in memory and in a private
 * preferences file, so it survives the death of the process.
 */
object BootGuard {
    private const val TAG = "GITANA_BOOT"
    private const val PREFS_NAME = "gitana_boot_guard"

    // Persistence keys
    private const val KEY_HAS_FAILURE = "has_failure"
    private const val KEY_FAILURE_STAGE = "failure_stage"
    private const val KEY_FAILURE_MESSAGE = "failure_message"
    private const val KEY_FAILURE_STACK = "failure_stack"
    private const val KEY_FAILURE_TIMESTAMP = "failure_timestamp"

    // In-memory cache of the failure state
    @Volatile
    private var inMemoryFailure: Failure? = null

    // True once startup has finished, so that a later crash is not reported as a startup failure.
    @Volatile
    private var bootComplete: Boolean = false

    private inline fun <T> safely(defaultValue: T, block: () -> T): T {
        return try {
            block()
        } catch (t: Throwable) {
            try {
                Log.e(TAG, "Exception swallowed in BootGuard internal operation", t)
            } catch (ignored: Throwable) {}
            defaultValue
        }
    }

    fun stageStart(stage: String) {
        safely(Unit) {
            try {
                Log.i(TAG, "START: $stage")
            } catch (_: Throwable) {}
        }
    }

    fun stageSuccess(stage: String) {
        safely(Unit) {
            try {
                Log.i(TAG, "SUCCESS: $stage")
            } catch (_: Throwable) {}
        }
    }

    /**
     * Runs [block] as the startup stage [stage]. A failure is recorded and swallowed.
     *
     * @return true when the stage finished, false when it failed and was recorded.
     */
    fun guard(context: Context?, stage: String, block: () -> Unit): Boolean {
        stageStart(stage)
        return try {
            block()
            stageSuccess(stage)
            true
        } catch (t: Throwable) {
            recordFailure(context, stage, t)
            false
        }
    }

    /** Tells the guard that startup has finished: a crash from now on is an ordinary crash. */
    fun markBootComplete() {
        bootComplete = true
    }

    /** True once [markBootComplete] has been called in this process. */
    fun isBootComplete(): Boolean = bootComplete

    /** Puts the guard back in its start state. For tests only. */
    internal fun resetForTesting() {
        inMemoryFailure = null
        bootComplete = false
    }

    /**
     * Records a startup failure.
     *
     * @param synchronous write the preferences before returning. Use it when the process is about to
     * die (an uncaught exception), because an asynchronous write would be lost.
     */
    fun recordFailure(context: Context?, stage: String, throwable: Throwable, synchronous: Boolean = false) {
        safely(Unit) {
            try {
                Log.e(TAG, "FAILURE at stage '$stage'", throwable)
            } catch (_: Throwable) {}

            val stackTrace = try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                sw.toString()
            } catch (_: Throwable) {
                try {
                    Log.getStackTraceString(throwable)
                } catch (_: Throwable) {
                    throwable.stackTraceToString()
                }
            }
            val timestamp = System.currentTimeMillis().toString()
            val message = throwable.message ?: throwable.javaClass.simpleName

            val failure = Failure(
                stage = stage,
                message = message,
                stackTrace = stackTrace,
                timestamp = timestamp,
            )

            inMemoryFailure = failure

            if (context != null) {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                    .putBoolean(KEY_HAS_FAILURE, true)
                    .putString(KEY_FAILURE_STAGE, stage)
                    .putString(KEY_FAILURE_MESSAGE, message)
                    .putString(KEY_FAILURE_STACK, stackTrace)
                    .putString(KEY_FAILURE_TIMESTAMP, timestamp)
                if (synchronous) editor.commit() else editor.apply()
            }
        }
    }

    fun hasFailure(context: Context?): Boolean {
        return safely(false) {
            if (inMemoryFailure != null) {
                true
            } else if (context != null) {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.getBoolean(KEY_HAS_FAILURE, false)
            } else {
                false
            }
        }
    }

    fun currentFailure(context: Context?): Failure? {
        return safely(null) {
            inMemoryFailure?.let { return@safely it }

            if (context != null) {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                if (prefs.getBoolean(KEY_HAS_FAILURE, false)) {
                    val stage = prefs.getString(KEY_FAILURE_STAGE, "") ?: ""
                    val message = prefs.getString(KEY_FAILURE_MESSAGE, "") ?: ""
                    val stackTrace = prefs.getString(KEY_FAILURE_STACK, "") ?: ""
                    val timestamp = prefs.getString(KEY_FAILURE_TIMESTAMP, "") ?: ""
                    val failure = Failure(stage, message, stackTrace, timestamp)
                    inMemoryFailure = failure
                    failure
                } else {
                    null
                }
            } else {
                null
            }
        }
    }

    fun clear(context: Context?) {
        safely(Unit) {
            inMemoryFailure = null
            if (context != null) {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().clear().apply()
            }
        }
    }

    data class Failure(
        val stage: String,
        val message: String,
        val stackTrace: String,
        val timestamp: String,
    )
}
