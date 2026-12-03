package com.inscopexlabs.gitana.gitbridge.ui.common

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Abstraction over copying handover credentials (session URL / local bearer) so clipboard
 * writes are marked sensitive (`ClipDescription.EXTRA_IS_SENSITIVE` on API 33+) and unit-testable.
 */
fun interface SensitiveClipboardCopier {
    fun copySensitive(label: String, secret: String): Boolean
}

class AndroidSensitiveClipboardCopier(context: Context) : SensitiveClipboardCopier {
    private val appContext: Context = context.applicationContext

    override fun copySensitive(label: String, secret: String): Boolean {
        val manager = appContext.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, secret).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        manager.setPrimaryClip(clip)
        return true
    }
}
