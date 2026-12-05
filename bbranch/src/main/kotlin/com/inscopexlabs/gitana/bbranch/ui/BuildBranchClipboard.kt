package com.inscopexlabs.gitana.bbranch.ui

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
