package com.inscopexlabs.gitana.gitbridge.diagnostics

import android.content.Context

/**
 * Diagnostic preferences (local, redacted diagnostics only).
 *
 * The bridge activity log switch is stored here but nothing reads it yet; it is the hook for the
 * bridge activity log that a later change adds.
 */
object DiagnosticPreferences {
    private const val PREFS_NAME = "gitana_diagnostics_prefs"

    fun isBridgeActivityLogEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(DiagnosticSettings.PREF_BRIDGE_ACTIVITY_LOG, false)

    fun setBridgeActivityLogEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(DiagnosticSettings.PREF_BRIDGE_ACTIVITY_LOG, enabled).apply()
    }
}
