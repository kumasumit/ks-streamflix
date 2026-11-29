package com.ks.streamflix.client.desktop

import com.ks.streamflix.client.DesktopVariant

/**
 * Which desktop client this is (specs/desktop-client.md): production, or the DEV build beside it.
 * It shares no identity, settings or files with the server app, whose own names are in
 * [DesktopVariant]; the client takes only the DEV switch and the server port from there.
 */
class ClientApp(val dev: Boolean) {
    /** The name people see. */
    val name = if (dev) "KS StreamFlix DEV" else "KS StreamFlix"
    /** The macOS bundle ID, and the data folder's name (the server's data folder is "KS StreamFlix"). */
    val id = if (dev) "com.ks.streamflix.client.dev" else "com.ks.streamflix.client"
    /** Settings in java.util.prefs; the server app uses com/ks/streamflix(-dev)/client. */
    val settingsNode = if (dev) "com/ks/streamflix-desktop-client-dev" else "com/ks/streamflix-desktop-client"
    /** Where a downloaded update is kept; the server app has its own. */
    val updateFolder = if (dev) "ks-streamflix-client-update-dev" else "ks-streamflix-client-update"

    companion object {
        val current get() = ClientApp(DesktopVariant.current.dev)
    }
}
