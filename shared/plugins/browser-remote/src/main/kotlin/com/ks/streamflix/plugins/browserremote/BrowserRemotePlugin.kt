package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.domain.Passwords
import com.ks.streamflix.server.domain.interfaceAddresses
import com.ks.streamflix.server.domain.localAddresses
import com.ks.streamflix.server.http.BrowserSite
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData
import com.ks.streamflix.server.plugin.StoredSetting
import com.ks.streamflix.server.plugin.fileBytes
import java.net.InetAddress
import java.nio.file.Files

/**
 * Plugin `browser-remote` (phase 2, train D; specs/browser-remote.md): browsing and playing in a
 * browser outside the home, over a publicly trusted certificate that renews by itself, with sign-ins
 * of its own. It needs trains B and D: without either it adds nothing, opens no port, contacts
 * nobody and reads and writes no file. This module is compiled only with train D.
 */
class BrowserRemotePlugin internal constructor(
    private val trainB: Boolean,
    private val trainD: Boolean,
    private val authority: () -> CertificateAuthority,
    private val addresses: () -> List<String>,
    private val clock: () -> Long,
    private val checkMillis: Long,
    private val iterations: Int,
    private val lookup: (String) -> List<InetAddress>,
    private val ownAddresses: () -> List<InetAddress>,
) : ServerPlugin {
    constructor() : this(
        Trains.B, Trains.D, { AcmeAuthority() }, ::localAddresses, System::currentTimeMillis, 60_000, Passwords.DEFAULT_ITERATIONS,
        { InetAddress.getAllByName(it).toList() }, ::interfaceAddresses,
    )

    override val id = "browser-remote"

    /** Set once installed with both trains on. */
    internal var service: BrowserRemote? = null
        private set
    internal var accounts: BrowserAccounts? = null
        private set

    // Keys, the certificate and "on" are never in a backup, and a restore sets them aside: restored
    // data does not open a port by itself. The sign-ins (password hashes) go into encrypted backups only.
    override fun storedData(dir: java.nio.file.Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?) =
        if (trainB && trainD) StoredData(
            settings = listOf(StoredSetting(ACCOUNTS) { all -> if (all) fileBytes(dir.resolve(ACCOUNTS)) else null }),
            replaced = listOf(SETTINGS) + KeyStorage.FILES,
        ) else StoredData()

    override fun install(context: PluginContext) {
        val listener = context.core.browser
        if (!trainB || !trainD || listener == null) return
        val core = context.core
        Files.createDirectories(context.dataDir)
        val accounts = BrowserAccounts(context.dataDir.resolve(ACCOUNTS), core.auth, clock, iterations)
        val site = SitePages(core, context.strings, accounts)
        val remote = BrowserRemote(
            context.dataDir.resolve(SETTINGS), KeyStorage(context.dataDir, core.secrets), listener, authority(),
            { name, certificate ->
                BrowserSite(name.host, certificate, SitePages.SESSION, accounts, SitePages.OPEN_PATHS, SitePages.PATHS) { site.routes(this) }
            },
            clock, checkMillis, lookup, ownAddresses,
        )
        service = remote
        this.accounts = accounts
        accounts.onEnded = listener::disconnect
        core.auth.onUserRemoved { accounts.removeUser(it) }
        val pages = ComputerPages(core, context.strings, remote, accounts, addresses)
        context.setRemoteSwitch(remote)
        context.addAdminPage("browser.title", ComputerPages.HOME)
        context.onStarted { port ->
            remote.defaultPort = if (port <= 65_531) port + 3 else port - 3
            remote.defaultChallengePort = if (port <= 65_531) port + 4 else port - 4
            remote.resume()
        }
        context.onStopped {
            remote.close()
            accounts.endAll()
        }
        context.routes { pages.routes(this) }
    }

    private companion object {
        const val SETTINGS = "settings.json"
        const val ACCOUNTS = "accounts.json"
    }
}
