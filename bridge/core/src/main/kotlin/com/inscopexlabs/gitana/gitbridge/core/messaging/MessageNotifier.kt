package com.inscopexlabs.gitana.gitbridge.core.messaging

/**
 * Port for posting and cancelling operator notifications about agent messages.
 * Implemented in the app module; core only depends on this interface.
 */
interface MessageNotifier {
    /**
     * Posts a notification for [message]. Returns the platform notification id on success,
     * or null when permission is denied / channel unavailable (caller must reject the message).
     */
    fun showMessageNotification(message: AgentMessage): NotificationPostOutcome

    /** Cancels any notification associated with [messageId]. */
    fun cancelMessageNotification(messageId: String)
}

/** Outcome of posting a message notification. */
sealed class NotificationPostOutcome {
    data class Posted(val notificationId: Int) : NotificationPostOutcome()
    data object PermissionDenied : NotificationPostOutcome()
    data object Failed : NotificationPostOutcome()
}
