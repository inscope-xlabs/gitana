package com.inscopexlabs.gitana.gitbridge.boot

import android.app.Activity
import android.content.Intent

/** Sends the operator to the recovery screen when the last start failed. */
object BootRoute {
    /**
     * Opens [RecoveryActivity] and finishes [activity] when a startup failure is recorded.
     *
     * @return true when the activity was redirected, so the caller must stop its own start-up.
     */
    fun redirectIfNeeded(activity: Activity): Boolean {
        return try {
            if (BootGuard.hasFailure(activity.applicationContext)) {
                val intent = Intent(activity, RecoveryActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(intent)
                activity.finish()
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            // Safe degradation: if anything fails within the routing logic, do not crash the app.
            false
        }
    }
}
