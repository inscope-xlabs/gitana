package com.inscopexlabs.gitana.bbranch.delivery

import android.content.Intent

/**
 * The reading of a text that was shared into the application.
 *
 * The three ways of handing a delivery in — the clipboard, a file and the share target of
 * Android — end in the same text, so that the check sees the same thing in every case
 * (decision D1 of the addendum).
 *
 * The module declares **no component of its own**, so the host application owns the
 * intent filter and hands the shared text to the module. The exact manifest change is
 * written down in the integration guide.
 */
object SharedDeliveryText {

    /** The media type of a shared delivery. */
    const val MIME_TYPE: String = "text/plain"

    /** The action of the share target. */
    const val ACTION_SEND: String = "android.intent.action.SEND"

    /**
     * The text that was shared into the application.
     *
     * @param intent the intent that started the screen.
     * @return the text, or null when the intent carries none.
     */
    fun readFrom(intent: Intent?): String? {
        if (intent == null || intent.action != ACTION_SEND) {
            return null
        }
        val extra = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return extra.takeIf { it.isNotBlank() }
    }
}
