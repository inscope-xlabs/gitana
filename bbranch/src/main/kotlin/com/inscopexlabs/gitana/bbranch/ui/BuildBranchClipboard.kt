package com.inscopexlabs.gitana.bbranch.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Copies the agent handoff prompt to the clipboard.
 *
 * The port exists so that the screen can be driven by a fake in a test, and so that the
 * Android clipboard implementation stays out of the screen itself.
 */
fun interface BuildBranchClipboard {

    /**
     * Copies [text] and reports whether the clipboard accepted it.
     */
    fun copy(text: String): Boolean
}

/**
 * The clipboard of the device.
 *
 * The copied instructions are marked as sensitive on Android 13 and later, so that the
 * system does not show them in the clipboard history.
 */
class AndroidBuildBranchClipboard(context: Context) : BuildBranchClipboard {

    private val appContext: Context = context.applicationContext

    override fun copy(text: String): Boolean {
        val manager = appContext.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(LABEL, text).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        manager.setPrimaryClip(clip)
        return true
    }

    private companion object {
        /** The label that the clipboard shows for the copied instructions. */
        const val LABEL = "Build Branch agent instructions"
    }
}
