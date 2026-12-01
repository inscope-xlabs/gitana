package com.inscopexlabs.gitana.gitbridge.approval

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.inscopexlabs.gitana.gitbridge.BridgeApplication

/**
 * Manifest-declared non-exported [BroadcastReceiver] for notification Approve / Decline actions.
 *
 * Standard 2 – Stage 4: The receiver holds no scope and no screen, and it is declared
 *                       non-exported, so only this application can raise the action.
 * Standard 2 – Stage 5: The receiver provider is constructor-injected, so the action
 *                       handling is exercised in tests without the framework instantiating
 *                       anything. The default provider reaches the receiver through the
 *                       application object, because a manifest-declared receiver is
 *                       created by the framework and cannot take a constructor argument;
 *                       that lookup is the one place a global is read, and it is recorded
 *                       as a deviation in the plan.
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
