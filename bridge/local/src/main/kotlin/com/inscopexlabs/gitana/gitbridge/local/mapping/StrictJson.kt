package com.inscopexlabs.gitana.gitbridge.local.mapping

/**
 * Delegates to the shared [com.inscopexlabs.gitana.task.contract.messaging.StrictJson]
 * so existing call sites keep compiling (plan revision 2, Milestone 1).
 */
internal object StrictJson {
    const val MAX_DEPTH = com.inscopexlabs.gitana.task.contract.messaging.StrictJson.MAX_DEPTH
    const val MAX_NUMBER_CHARS =
        com.inscopexlabs.gitana.task.contract.messaging.StrictJson.MAX_NUMBER_CHARS

    fun isStrictObject(text: String): Boolean =
        com.inscopexlabs.gitana.task.contract.messaging.StrictJson.isStrictObject(text)
}
