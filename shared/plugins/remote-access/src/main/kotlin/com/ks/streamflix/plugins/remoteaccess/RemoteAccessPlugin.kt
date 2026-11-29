package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.Trains
import com.ks.streamflix.server.domain.globalIpv6Addresses
import com.ks.streamflix.server.domain.interfaceAddresses
import com.ks.streamflix.server.domain.localAddresses
import com.ks.streamflix.server.http.DevicePrincipal
import com.ks.streamflix.server.plugin.Core
import com.ks.streamflix.server.plugin.DEVICE_AUTH
import com.ks.streamflix.server.plugin.PluginContext
import com.ks.streamflix.server.plugin.ServerPlugin
import com.ks.streamflix.server.plugin.StoredData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.net.InetAddress

/**
 * Plugin `remote-access` (phase 2, train D; specs/remote-listener.md, specs/endpoints.md): the
 * dashboard page that sets up remote access on the server computer, "Stop remote access", and the
 * signed list of the server's addresses for paired devices. It needs train B,
 * whose device permissions say who may connect: without B or D it adds nothing, opens no port and
 * reads and writes no file.
 */
class RemoteAccessPlugin(
    private val trainB: Boolean = Trains.B,
    private val trainD: Boolean = Trains.D,
    private val addresses: () -> List<String> = ::localAddresses,
    private val ipv6: () -> List<InetAddress> = ::globalIpv6Addresses,
    private val interfaces: () -> List<InetAddress> = ::interfaceAddresses,
    private val clock: () -> Long = System::currentTimeMillis,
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
        val core = context.core
        val remote = RemoteAccess(context.dataDir.resolve(SETTINGS), listener, ipv6, clock)
        service = remote
        val pages = RemotePages(core, context.strings, remote, addresses, interfaces)
        val signer = core.identity?.let { EndpointSigner(it, clock) }
        context.setRemoteSwitch(remote)
        context.addAdminPage("remote.title", RemotePages.HOME)
        context.onStarted { port ->
            remote.defaultPort = if (port <= 65_533) port + 2 else port - 2
            remote.resume()
        }
        if (signer != null) context.openToRemote("GET ${EndpointsApi.BASE}")
        context.routes {
            pages.routes(this)
            if (signer != null) endpoints(core, remote, signer)
        }
    }

    /**
     * The signed addresses, for a paired device that sends its credential itself: never a browser, so
     * the home network's addresses are on no page. Those from outside only while remote access is on
     * and this device is allowed to use it.
     */
    private fun Route.endpoints(core: Core, remote: RemoteAccess, signer: EndpointSigner) {
        authenticate(DEVICE_AUTH) {
            get(EndpointsApi.BASE) {
                // A cookie is not enough.
                if (call.request.headers[HttpHeaders.Authorization] == null) {
                    call.respond(HttpStatusCode.Unauthorized, ApiError("auth.error.signIn"))
                    return@get
                }
                val device = call.principal<DevicePrincipal>()!!.deviceId
                val port = core.info().port
                val home = addresses().map { "${if (':' in it) "[$it]" else it}:$port" }
                val outside = if (core.mayConnectRemotely(device)) remote.remoteEndpoints() else emptyList()
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.respond(signer.sign(home, outside))
            }
        }
    }

    private companion object {
        const val SETTINGS = "settings.json"
    }
}
