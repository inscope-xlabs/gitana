package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import com.inscopexlabs.gitana.gitbridge.boot.BootGuard
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Global uncaught exception handler.
 *
 * - Logs every uncaught exception to logcat.
 * - Appends a crash report to internal storage, rotated at [MAX_LOG_SIZE].
 * - Shows an error screen instead of the bare system dialog: [CrashActivity] (stack trace) in
 *   debug builds, [UserFacingErrorActivity] (reference code only) in release builds.
 * - Passes the crash to the previous handler only when no error screen could be started.
 *
 * Everything that leaves this class (logcat, file, screen, share) goes through
 * [DiagnosticRedactor] first, so a credential in an exception message is not kept.
 */
class GlobalExceptionHandler(
    context: Context,
) : Thread.UncaughtExceptionHandler {

    companion object {
        const val CRASH_LOG_FILE = "crash_logs.txt"
        const val MAX_LOG_SIZE = 5L * 1024L * 1024L // 5 MB
        const val REFERENCE_PREFIX = "GITANA-"
        private const val TAG = "GITANA_CRASH"

        private val fileLock = Any()

        /** Installs the handler once; a second call is ignored. Call it first in `Application.onCreate`. */
        fun install(context: Context) {
            if (Thread.getDefaultUncaughtExceptionHandler() is GlobalExceptionHandler) return
            Thread.setDefaultUncaughtExceptionHandler(GlobalExceptionHandler(context))
        }
    }

    private val defaultHandler: Thread.UncaughtExceptionHandler? =
        Thread.getDefaultUncaughtExceptionHandler()

    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    internal var crashActivityLaunched = false

    internal var processTerminator: () -> Unit = {
        try {
            Thread.sleep(300) // give the startActivity() IPC time to land before the process ends
        } catch (_: InterruptedException) {
        }
        android.os.Process.killProcess(android.os.Process.myPid())
        kotlin.system.exitProcess(10)
    }

    internal fun isDebugBuild(): Boolean = try {
        (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    } catch (_: Throwable) {
        true
    }

    internal fun getVersionName(): String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0"
    } catch (_: Throwable) {
        "1.0"
    }

    internal fun getVersionCode(): Long = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).longVersionCode
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionCode.toLong()
        }
    } catch (_: Throwable) {
        1L
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            val referenceCode = generateReferenceCode()
            val crashReport = buildCrashReport(thread, throwable, referenceCode)

            Log.e(
                TAG,
                DiagnosticRedactor.redact(
                    "Uncaught exception on thread ${thread.name}: ${Log.getStackTraceString(throwable)}",
                ),
            )

            writeCrashLog(crashReport)
            launchErrorActivity(throwable, crashReport, referenceCode)
        } catch (e: Exception) {
            try {
                Log.e(TAG, "Exception inside exception handler", e)
            } catch (_: Throwable) {
            }
        }

        if (!crashActivityLaunched) {
            defaultHandler?.uncaughtException(thread, throwable)
        }

        processTerminator()
    }

    internal fun generateReferenceCode(): String =
        REFERENCE_PREFIX + java.lang.Long.toString(System.currentTimeMillis(), 36).uppercase(Locale.US)

    internal fun launchErrorActivity(throwable: Throwable, fullReport: String, referenceCode: String) {
        val redactedReport = DiagnosticRedactor.redact(fullReport)
        val intent = if (isDebugBuild()) {
            val metadata = buildString {
                appendLine("Manufacturer: ${Build.MANUFACTURER}")
                appendLine("Model: ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                append("App Version: ${getVersionName()} (${getVersionCode()})")
            }
            Intent(appContext, CrashActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra(CrashActivity.EXTRA_EXCEPTION_TYPE, throwable.javaClass.name)
                putExtra(CrashActivity.EXTRA_MESSAGE, DiagnosticRedactor.redact(throwable.message ?: "No message"))
                putExtra(CrashActivity.EXTRA_METADATA, metadata)
                putExtra(CrashActivity.EXTRA_STACK_TRACE, DiagnosticRedactor.redact(stackTraceOf(throwable)))
                putExtra(CrashActivity.EXTRA_FULL_REPORT, redactedReport)
            }
        } else {
            Intent(appContext, UserFacingErrorActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                putExtra(UserFacingErrorActivity.EXTRA_REFERENCE_CODE, referenceCode)
                putExtra(UserFacingErrorActivity.EXTRA_FULL_REPORT, redactedReport)
            }
        }
        appContext.startActivity(intent)
        crashActivityLaunched = true
    }

    private fun stackTraceOf(throwable: Throwable): String {
        val writer = StringWriter()
        throwable.printStackTrace(PrintWriter(writer))
        return writer.toString()
    }

    internal fun buildCrashReport(thread: Thread, throwable: Throwable, referenceCode: String): String {
        val report = buildString {
            appendLine("====================================================")
            appendLine("GITANA CRASH REPORT")
            appendLine("====================================================")

            appendLine("Reference Code : $referenceCode")
            appendLine("Timestamp      : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}")
            appendLine("Thread         : ${thread.name}")
            appendLine("Thread ID      : ${thread.id}")

            appendLine()
            appendLine("APPLICATION")
            appendLine("Package        : ${appContext.packageName}")
            appendLine("Version Name   : ${getVersionName()}")
            appendLine("Version Code   : ${getVersionCode()}")
            appendLine("Debug Build    : ${isDebugBuild()}")
            appendLine("Startup Done   : ${BootGuard.isBootComplete()}")

            appendLine()
            appendLine("DEVICE")
            appendLine("Manufacturer   : ${Build.MANUFACTURER}")
            appendLine("Brand          : ${Build.BRAND}")
            appendLine("Model          : ${Build.MODEL}")
            appendLine("Device         : ${Build.DEVICE}")
            appendLine("Product        : ${Build.PRODUCT}")

            appendLine()
            appendLine("ANDROID")
            appendLine("Release        : ${Build.VERSION.RELEASE}")
            appendLine("SDK            : ${Build.VERSION.SDK_INT}")
            appendLine("Codename       : ${Build.VERSION.CODENAME}")

            appendLine()
            appendLine("EXCEPTION")
            appendLine("Type           : ${throwable.javaClass.name}")
            appendLine("Message        : ${throwable.message}")

            appendLine()
            appendLine("STACK TRACE")
            appendLine(stackTraceOf(throwable))

            var cause = throwable.cause
            while (cause != null) {
                appendLine()
                appendLine("CAUSED BY")
                appendLine(Log.getStackTraceString(cause))
                cause = cause.cause
            }

            appendLine("====================================================")
            appendLine()
        }
        return DiagnosticRedactor.redact(report)
    }

    internal fun writeCrashLog(report: String) {
        synchronized(fileLock) {
            try {
                val file = File(appContext.filesDir, CRASH_LOG_FILE)

                if (file.exists() && (file.length() + report.length > MAX_LOG_SIZE)) {
                    val rotated = File(appContext.filesDir, "$CRASH_LOG_FILE.1")
                    if (rotated.exists()) rotated.delete()
                    file.renameTo(rotated)
                }

                FileOutputStream(file, true).bufferedWriter().use { writer ->
                    writer.write(DiagnosticRedactor.redact(report))
                    writer.flush()
                }
            } catch (e: Exception) {
                try {
                    Log.e(TAG, "Failed to write crash log to file", e)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
