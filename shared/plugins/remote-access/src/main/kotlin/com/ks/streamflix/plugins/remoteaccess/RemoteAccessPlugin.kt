package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.domain.localAddresses
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData

/**
 * Plugin `remote-access` (phase 2, train D; specs/remote-listener.md): the dashboard page that turns
 * the remote listener on and off on the server computer, and "Stop remote access". It needs train B,
 * whose device permissions say who may connect: without B or D it adds nothing, opens no port and
 * reads and writes no file.
 */
class RemoteAccessPlugin(
    private val trainB: Boolean = Trains.B,
    private val trainD: Boolean = Trains.D,
    private val addresses: () -> List<String> = ::localAddresses,
) : ServerPlugin {
    override val id = "remote-access"

    /** Set once installed with both trains on. */
    internal var service: RemoteAccess? = null
        private set

    // Never in a backup, and set aside by a restore: restored data does not open a port by itself.
    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        if (trainB && trainD) StoredData(replaced = listOf(SETTINGS)) else StoredData()

    override fun install(context: PluginContext) {
        val listener = context.core.remote
        if (!trainB || !trainD || listener == null) return
        val remote = RemoteAccess(context.dataDir.resolve(SETTINGS), listener)
        service = remote
        val pages = RemotePages(context.core, context.strings, remote, addresses)
        context.setRemoteSwitch(remote)
        context.addAdminPage("remote.title", RemotePages.HOME)
        context.onStarted { port ->
            remote.defaultPort = if (port <= 65_533) port + 2 else port - 2
            remote.resume()
        }
        context.routes { pages.routes(this) }
    }

    private companion object {
        const val SETTINGS = "settings.json"
    }
}
