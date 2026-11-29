package com.ks.streamflix.browserremote

import com.ks.streamflix.plugins.browserremote.BrowserRemotePlugin
import com.ks.streamflix.server.plugin.ServerPlugin

/** Phase 2, train D is on (shared/browser-remote-wiring): the server apps include browser remote access. */
fun browserRemotePlugins(): List<ServerPlugin> = listOf(BrowserRemotePlugin())
