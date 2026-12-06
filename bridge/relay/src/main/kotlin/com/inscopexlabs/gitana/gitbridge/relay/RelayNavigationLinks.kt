package com.inscopexlabs.gitana.gitbridge.relay

import java.net.URI

/** The addresses of the relay's navigation links (plan tasks E1 and E8). */
object RelayNavigationLinks {

    /** The navigation route of the relay service. */
    private const val NAVIGATION_PATH = "/gitana/nav/v1/s"

    /** What a link's capability is appended to, or null while the relay is not configured. */
    fun base(config: RelayConfig): String? {
        if (config.validate() !is RelayConfigValidation.Valid) return null
        // The connect URL was validated as `wss` with a host and no user information.
        return "https://${URI(config.connectUrl).rawAuthority}$NAVIGATION_PATH?t="
    }
}
