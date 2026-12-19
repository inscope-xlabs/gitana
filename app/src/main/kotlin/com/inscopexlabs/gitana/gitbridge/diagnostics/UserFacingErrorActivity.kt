package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.inscopexlabs.gitana.gitbridge.R

/**
 * Release-build counterpart to [CrashActivity], shown after an uncaught exception instead of the
 * bare system dialog.
 *
 * It shows no exception type, message or stack trace: only a short reference code the user can
 * quote, which matches the entry [GlobalExceptionHandler] wrote to crash_logs.txt. The redacted
 * report is held in memory only so the user can choose to share it; it is never displayed.
 *
 * If this screen cannot be drawn it degrades to a Toast and finishes rather than crash again.
 */
class UserFacingErrorActivity : ComponentActivity() {
    companion object {
        private const val TAG = "GITANA_ERROR_UI"

        const val EXTRA_REFERENCE_CODE = "extra_reference_code"
        const val EXTRA_FULL_REPORT = "extra_full_report"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_user_facing_error)
            setupUI()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize UserFacingErrorActivity UI safely", t)
            try {
                Toast.makeText(this, getString(R.string.error_fallback_toast), Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
            }
            finish()
        }
    }

    private fun setupUI() {
        val tvReferenceCode: TextView = findViewById(R.id.tvReferenceCode)
        val btnRestart: Button = findViewById(R.id.btnErrorRestart)
        val btnShare: Button = findViewById(R.id.btnErrorShare)

        val referenceCode = intent.getStringExtra(EXTRA_REFERENCE_CODE) ?: getString(R.string.error_unknown_reference)
        val fullReport = intent.getStringExtra(EXTRA_FULL_REPORT) ?: ""

        tvReferenceCode.text = getString(R.string.error_reference_format, referenceCode)

        btnRestart.setOnClickListener {
            try {
                val relaunch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (relaunch != null) startActivity(relaunch)
                finishAffinity()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to restart application", t)
                Toast.makeText(this, R.string.error_restart_failed, Toast.LENGTH_SHORT).show()
            }
        }

        btnShare.setOnClickListener {
            try {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, getString(R.string.error_share_subject, referenceCode))
                    putExtra(Intent.EXTRA_TEXT, getString(R.string.error_share_body, referenceCode, fullReport))
                }
                startActivity(Intent.createChooser(sendIntent, getString(R.string.error_share_chooser_title)))
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to share diagnostic report", t)
                Toast.makeText(this, R.string.error_share_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
