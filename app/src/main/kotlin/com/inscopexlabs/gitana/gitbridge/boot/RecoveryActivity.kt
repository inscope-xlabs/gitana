package com.inscopexlabs.gitana.gitbridge.boot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.inscopexlabs.gitana.gitbridge.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shown instead of the main screen when the last start failed. It shows what failed, lets the operator
 * copy a report, and restarts the app after clearing the record.
 *
 * It uses plain platform views and reads nothing from the application graph, so it still works when the
 * graph is the thing that failed.
 */
class RecoveryActivity : ComponentActivity() {
    private companion object {
        const val TAG = "GITANA_RECOVERY"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_recovery)
            setupUI()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize RecoveryActivity UI safely", t)
            // Even if the layout fails to inflate, do not crash.
            // Show a minimal message and finish to avoid boot loops.
            try {
                Toast.makeText(this, getString(R.string.recovery_fallback_toast), Toast.LENGTH_LONG).show()
            } catch (ignored: Throwable) {}
            finish()
        }
    }

    private fun setupUI() {
        val tvStage: TextView = findViewById(R.id.tvStage)
        val tvMessage: TextView = findViewById(R.id.tvMessage)
        val tvMetadata: TextView = findViewById(R.id.tvMetadata)
        val tvStackTrace: TextView = findViewById(R.id.tvStackTrace)
        val btnCopy: Button = findViewById(R.id.btnCopy)
        val btnRetry: Button = findViewById(R.id.btnRetry)

        val failure = BootGuard.currentFailure(applicationContext)
        val stageText = failure?.stage ?: getString(R.string.recovery_unknown_stage)
        val messageText = failure?.message ?: getString(R.string.recovery_unknown_message)
        val stackText = failure?.stackTrace ?: ""
        val timestampStr = failure?.timestamp ?: System.currentTimeMillis().toString()

        val dateStr = try {
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            format.format(Date(timestampStr.toLong()))
        } catch (e: Exception) {
            timestampStr
        }

        val appVersionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) {
            "1.0"
        }

        val appVersionCode = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageManager.getPackageInfo(packageName, 0).longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
            }
        } catch (e: Exception) {
            1L
        }

        val isDebug = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val buildType = if (isDebug) "debug" else "release"

        val metadataText = """
            App Version: $appVersionName ($appVersionCode)
            Build Variant: $buildType
            Device: ${Build.MANUFACTURER} ${Build.MODEL}
            Android OS: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
            Timestamp: $dateStr
        """.trimIndent()

        tvStage.text = stageText
        tvMessage.text = messageText
        tvMetadata.text = metadataText
        tvStackTrace.text = stackText

        btnCopy.setOnClickListener {
            try {
                // Joined explicitly: trimIndent() over interpolated multi-line values
                // finds an indent of 0 and leaves the leading spaces in place.
                val reportText = listOf(
                    "=== GITANA STARTUP FAILURE REPORT ===",
                    "Stage: $stageText",
                    "Message: $messageText",
                    "",
                    "=== Device Metadata ===",
                    metadataText,
                    "",
                    "=== Stack Trace ===",
                    stackText,
                ).joinToString("\n")

                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("Gitana Diagnostic Report", reportText)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, R.string.recovery_copied, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to copy diagnostic report", t)
                Toast.makeText(this, getString(R.string.recovery_copy_failed), Toast.LENGTH_SHORT).show()
            }
        }

        btnRetry.setOnClickListener {
            try {
                BootGuard.clear(applicationContext)
                val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (intent != null) {
                    startActivity(intent)
                }
                finishAffinity()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to restart application", t)
                Toast.makeText(this, getString(R.string.recovery_restart_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }
}
