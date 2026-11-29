package com.ks.streamflix.plugins.networkadmin

import com.ks.streamflix.server.plugin.fileBytes
import com.ks.streamflix.server.plugin.StoredSetting
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.domain.localAddresses
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import java.net.InetAddress

/**
 * Plugin `network-admin` (phase 2, train B; specs/network-admin.md): a few administration tasks from
 * a browser on the home network, over the server's TLS listener. Off until the administrator sets a
 * passphrase and turns it on at the server computer. Without the train it adds nothing: no route, no
 * page, no link, and no file is read or written.
 */
class NetworkAdminPlugin(
    private val enabled: Boolean = Trains.B,
    private val clock: () -> Long = System::currentTimeMillis,
    private val iterations: Int = Passwords.DEFAULT_ITERATIONS,
    private val addresses: () -> List<String> = ::localAddresses,
    /** The names a browser may reach this computer by, besides its addresses. */
    private val computerName: () -> String? = { runCatching { InetAddress.getLocalHost().hostName }.getOrNull() },
) : ServerPlugin {
    override val id = "network-admin"

    // Its passphrase's hash: only in an encrypted backup. Restored without it, it is off.
    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) = StoredData(
        settings = listOf(StoredSetting("settings.json") { all -> if (all) fileBytes(dir.resolve("settings.json")) else null }),
    )

    /** Set once installed with the train on. */
    internal var service: NetworkAdmin? = null
        private set

    override fun install(context: PluginContext) {
        if (!enabled) return
        val admin = NetworkAdmin(context.dataDir.resolve("settings.json"), context.core.auth, clock, iterations)
        service = admin
        val computer = ComputerPages(context.core, context.strings, admin, addresses)
        val network = NetworkPages(context.core, context.strings, admin, computerName)
        context.addAdminPage("netadmin.title", ComputerPages.HOME)
        context.openToHomeNetwork(NetworkPages.PATHS) { admin.isOn }
        context.routes {
            computer.routes(this)
            network.routes(this)
        }
    }
}
