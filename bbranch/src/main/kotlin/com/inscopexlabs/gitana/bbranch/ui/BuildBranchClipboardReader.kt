package com.inscopexlabs.gitana.bbranch.ui

import android.content.ClipboardManager
import android.content.Context

/**
 * Reads the text that the operator pasted into the clipboard.
 *
 * The port exists so that the screen can be driven by a fake in a test, and so that the
 * Android clipboard stays out of the screen itself.
 */
fun interface BuildBranchClipboardReader {

    /**
     * The text of the clipboard, or null when the clipboard holds no text.
     */
    fun read(): String?
}

/**
 * The clipboard of the device, read as plain text.
 */
class AndroidBuildBranchClipboardReader(context: Context) : BuildBranchClipboardReader {

    private val appContext: Context = context.applicationContext

    override fun read(): String? {
        val manager = appContext.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) {
            return null
        }
        return clip.getItemAt(0).coerceToText(appContext)?.toString()
    }
}
