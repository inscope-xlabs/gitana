package com.inscopexlabs.gitana.bbranch.ui

import android.content.Context
import android.content.Intent

/**
 * Hands the agent handoff prompt to another application.
 *
 * The port exists so that the screen can be driven by a fake in a test, and so that the
 * Android share sheet stays out of the screen itself.
 */
fun interface BuildBranchShare {

    /**
     * Shares [text] under [title] and reports whether the share sheet was opened.
     */
    fun share(title: String, text: String): Boolean
}

/**
 * The share sheet of the device.
 *
 * The instructions carry no secret, so they may be shared like any other text.
 */
class AndroidBuildBranchShare(context: Context) : BuildBranchShare {

    private val appContext: Context = context.applicationContext

    override fun share(title: String, text: String): Boolean {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(intent, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
