package com.ks.streamflix.browserremote

import com.ks.streamflix.server.plugin.ServerPlugin

/** Phase 2, train D is off (shared/browser-remote-wiring): no browser remote access, and no ACME code. */
fun browserRemotePlugins(): List<ServerPlugin> = emptyList()
