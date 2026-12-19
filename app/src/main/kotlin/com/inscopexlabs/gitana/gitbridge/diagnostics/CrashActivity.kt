package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.inscopexlabs.gitana.gitbridge.R

/**
 * On-screen crash report for debug builds, started by [GlobalExceptionHandler] right after an
 * uncaught exception. It is separate from the startup recovery screen: the two failure classes do
 * not share BootGuard's startup-only state.
 *
 * It reads everything from Intent extras, since it starts from inside the crash handler and must
 * not depend on anything that may also be broken. The extras are redacted before they get here.
 */
class CrashActivity : ComponentActivity() {
    companion object {
        private const val TAG = "GITANA_CRASH_UI"

        const val EXTRA_EXCEPTION_TYPE = "extra_exception_type"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_METADATA = "extra_metadata"
        const val EXTRA_STACK_TRACE = "extra_stack_trace"
        const val EXTRA_FULL_REPORT = "extra_full_report"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_crash)
            setupUI()
        } catch (t: Throwable) {
            // A failure to draw this screen must never become a second crash.
            Log.e(TAG, "Failed to initialize CrashActivity UI safely", t)
            try {
                Toast.makeText(this, getString(R.string.crash_fallback_toast), Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
            }
            finish()
        }
    }

    private fun setupUI() {
        val tvExceptionType: TextView = findViewById(R.id.tvExceptionType)
        val tvMessage: TextView = findViewById(R.id.tvMessage)
        val tvMetadata: TextView = findViewById(R.id.tvMetadata)
        val tvStackTrace: TextView = findViewById(R.id.tvStackTrace)
        val btnCopy: Button = findViewById(R.id.btnCopy)
        val btnRestart: Button = findViewById(R.id.btnRestart)

        val fullReport = intent.getStringExtra(EXTRA_FULL_REPORT) ?: ""

        tvExceptionType.text = intent.getStringExtra(EXTRA_EXCEPTION_TYPE) ?: getString(R.string.crash_unknown_type)
        tvMessage.text = intent.getStringExtra(EXTRA_MESSAGE) ?: getString(R.string.crash_unknown_message)
        tvMetadata.text = intent.getStringExtra(EXTRA_METADATA) ?: ""
        tvStackTrace.text = intent.getStringExtra(EXTRA_STACK_TRACE) ?: ""

        btnCopy.setOnClickListener {
            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Gitana Crash Report", fullReport))
                Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to copy crash report", t)
                Toast.makeText(this, getString(R.string.crash_copy_failed), Toast.LENGTH_SHORT).show()
            }
        }

        btnRestart.setOnClickListener {
            try {
                val relaunch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (relaunch != null) startActivity(relaunch)
                finishAffinity()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to restart application", t)
                Toast.makeText(this, getString(R.string.crash_restart_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }
}
