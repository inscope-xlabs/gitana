package com.inscopexlabs.gitana.gitbridge.approval

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.inscopexlabs.gitana.gitbridge.BridgeApplication

/**
 * Manifest-declared non-exported [BroadcastReceiver] for notification Approve / Decline actions.
 */
class ApprovalBroadcastReceiver(
    private val receiverProvider: (Context) -> ApprovalNotificationReceiver? = { ctx ->
        (ctx.applicationContext as? BridgeApplication)?.bridgeGraph?.approvalNotificationReceiver
    },
) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val receiver = receiverProvider(context) ?: return
        receiver.onNotificationIntentAction(
            action = intent.action,
            requestId = intent.getStringExtra(ApprovalNotificationReceiver.EXTRA_REQUEST_ID),
            approvalToken = intent.getStringExtra(ApprovalNotificationReceiver.EXTRA_APPROVAL_TOKEN),
        )
    }
}
