package com.ks.streamflix.server.plugin

import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.server.details.DetailsService
import com.ks.streamflix.server.details.MetadataProvider
import com.ks.streamflix.server.domain.AccessPolicy
import com.ks.streamflix.server.domain.AccessService
import com.ks.streamflix.server.domain.AuthService
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.StreamKeys
import com.ks.streamflix.server.lang.Strings
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.server.routing.Route
import java.nio.file.Path

/**
 * A feature outside the core (specs/media-server-plan.md, "A minimal core, plugins for the rest").
 * Each app's entry point passes the plugins it includes; the core never knows which exist.
 */
interface ServerPlugin {
    /** Stable and unique: `web`, `watch-state`. Its language files are packed at `lang/<id>/`. */
    val id: String

    /** Called once, before the server starts listening. */
    fun install(context: PluginContext)

    /** What this plugin keeps in its folder [dir], for backups ([StoredData]); [secrets] as [Core.secrets]. */
    fun storedData(dir: Path, secrets: com.ks.streamflix.secrets.ProtectedSecrets?): StoredData = StoredData()

    /**
     * Called before the core opens anything in the data folder, so a plugin may copy or replace what
     * is there. What it returns is closed when the server stops, or when it cannot start.
     */
    fun prepare(folder: DataFolder): AutoCloseable? = null
}

/**
 * What the stream route sends for a video of a photo library. Such a file says where it was filmed,
 * so the core never sends it as it is: without a plugin that gives a clean copy, it is not sent.
 */
fun interface PhotoVideoContent {
    suspend fun of(file: Path, type: ContentType): OutgoingContent
}

/** The core's services, as plugins see them. */
class Core(
    val auth: AuthService,
    val libraries: LibraryService,
    val streamKeys: StreamKeys,
    internal val details: DetailsService,
    /** PIN pairing of devices (specs/plan-phase1-security.md). */
    val pairing: com.ks.streamflix.server.domain.PairingService,
    /** The name clients show; the owner can change it on the dashboard. */
    val serverName: com.ks.streamflix.server.domain.ServerName,
    /** Keys moved to the system's secure store (phase 2, train B); null: files only. A plugin with a secret uses it. */
    val secrets: com.ks.streamflix.secrets.ProtectedSecrets? = null,
    /** The SHA-256 of the TLS certificate, for someone who checks it in a browser. */
    val certificateSha256: String = "",
    /** The server's key and certificate: for the plugin that moves a server to another computer (train C). */
    val identity: com.ks.streamflix.server.domain.ServerIdentity? = null,
    /** Phase 2, train D: guessing at sign-in and pairing is locked out ([com.ks.streamflix.server.domain.AttemptLimit]). */
    val hardened: Boolean = false,
    private val describe: suspend () -> ServerInfo,
) {
    /** The remote listener (phase 2, train D); null without the train. Only a plugin opens it. */
    var remote: com.ks.streamflix.server.http.RemoteListener? = null
        internal set

    /** The browser listener (phase 2, train D; specs/browser-remote.md); null without the train. Only a plugin opens it. */
    var browser: com.ks.streamflix.server.http.BrowserListener? = null
        internal set

    internal val remoteSwitches: MutableList<RemoteSwitch> = java.util.concurrent.CopyOnWriteArrayList()

    /**
     * "Stop remote access": everything a plugin opened to the internet. On while any of it is, and
     * turning it off turns all of it off; null when no plugin can open anything.
     */
    val remoteSwitch: RemoteSwitch?
        get() = remoteSwitches.takeIf { it.isNotEmpty() }?.let {
            object : RemoteSwitch {
                override val isOn: Boolean get() = remoteSwitches.any { it.isOn }

                override fun turnOff() {
                    // One that fails must not leave another open.
                    val failed = remoteSwitches.mapNotNull { runCatching(it::turnOff).exceptionOrNull() }
                    failed.firstOrNull()?.let { throw it }
                }
            }
        }

    /** The plugins' API routes that also answer on the browser listener ([PluginContext.openToBrowser]). */
    internal val browserRoutes: MutableList<com.ks.streamflix.server.http.RemoteRoute> = java.util.concurrent.CopyOnWriteArrayList()

    /** The plugins' API routes that also answer on the remote listener ([PluginContext.openToRemote]). */
    internal val remoteRoutes: MutableList<com.ks.streamflix.server.http.RemoteRoute> = java.util.concurrent.CopyOnWriteArrayList()

    /** Whether a plugin opened [method] + [path] to the remote listener. */
    fun allowsRemote(method: String, path: String): Boolean = remoteRoutes.any { it.match(method, path) != null }

    /** Which copy of this identity runs, once it has been moved (phase 2, train C); null: never moved. */
    @Volatile var instance: Long? = null
        internal set

    val info: suspend () -> ServerInfo = { describe().let { found -> instance?.let { found.copy(instance = it) } ?: found } }

    /** Single-use tokens that open the owner's browser session on this computer. */
    val adminTokens = com.ks.streamflix.server.domain.AdminTokens()

    /** Open streams per paired device; revoking a device closes them. */
    val openStreams = com.ks.streamflix.server.domain.OpenStreams()

    init {
        auth.onDevicesRevoked { openStreams.close(it) }
    }

    /** How thumbnails and converted pictures are made: at low priority, held back while someone streams. */
    val pictures: com.ks.streamflix.server.details.PictureWork get() = details.pictures

    /** Who may see what. Plugins that serve items check [AccessService.item] for the signed-in user. */
    val access = AccessService(libraries)

    /** What the metadata plugins know about [item] (merged), for plugins such as `users` (age ratings). */
    suspend fun itemDetails(item: com.ks.streamflix.api.Item): com.ks.streamflix.api.ItemDetails = details.details(item, libraries.fileOf(item.id))

    /** Set by the plugin that lets a paired device choose who watches; null: the user it was paired for. */
    @Volatile var deviceViewers: com.ks.streamflix.server.domain.DeviceViewers? = null
        internal set

    /**
     * Who [deviceId] watches as now, for a request that carries no sign-in of its own (a stream link,
     * a conversion made for user [userId]); null when the device may no longer watch.
     */
    suspend fun deviceViewer(deviceId: Long, userId: Long?): com.ks.streamflix.server.domain.Principal? {
        val device = auth.deviceHolder(deviceId) ?: return null
        val viewers = deviceViewers ?: return device
        val user = viewers.stillWatching(deviceId, userId ?: return null) ?: return null
        return com.ks.streamflix.server.domain.Principal(user, deviceId)
    }

    /**
     * Whether [deviceId] may connect from outside the home network: only when the administrator
     * allowed it. The remote listener (phase 2, train D) asks this for every request, and closes
     * the device's remote connections when it stops being true.
     */
    suspend fun mayConnectRemotely(deviceId: Long): Boolean = deviceViewers?.remoteAllowed(deviceId) == true

    /** Set by the plugin that serves a photo library's videos. */
    @Volatile var photoVideos: PhotoVideoContent? = null

    /** Whether a stream is being watched; plugins that serve video wrap their answers in [StreamActivity.serving]. */
    val streaming = com.ks.streamflix.server.domain.StreamActivity()

    init {
        // HLS players fetch in bursts: a few quiet seconds still count as someone watching.
        details.pictures.busy = { streaming.activeWithin(15_000) }
    }

    /** Pages that also answer on the home-network listener ([PluginContext.openToHomeNetwork]). */
    internal val homeNetworkPages: MutableList<HomeNetworkPages> = java.util.concurrent.CopyOnWriteArrayList()

    /** Settings pages that plugins add for the owner: (language-file key of the label, path). The `web` plugin links them. */
    val adminPages: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()

    /** Browser pages that plugins add for every signed-in user, as [adminPages], optionally gated on the user's libraries. */
    val pages: MutableList<DashboardPage> = java.util.concurrent.CopyOnWriteArrayList()
}

/** A browser page a plugin adds to the home dashboard; [visible] decides whether it is linked for the user's libraries. */
data class DashboardPage(
    val labelKey: String,
    val path: String,
    val visible: (List<com.ks.streamflix.api.Library>) -> Boolean = { true },
)

/** Remote access as the administrator turned it on or off (phase 2, train D). */
interface RemoteSwitch {
    val isOn: Boolean

    /** "Stop remote access": closes the remote port and its connections, and keeps it off. */
    fun turnOff()
}

internal class HomeNetworkPages(val paths: Set<String>, val open: () -> Boolean)

class PluginContext internal constructor(
    val core: Core,
    val strings: Strings,
    /** The plugin's own folder for its files, created on first use. */
    val dataDir: Path,
    private val pluginId: String,
) {
    internal val routes = mutableListOf<Route.() -> Unit>()
    internal val startListeners = mutableListOf<(Int) -> Unit>()
    internal val stopListeners = mutableListOf<() -> Unit>()

    /** Called once the server listens, with its HTTP port. */
    fun onStarted(listener: (port: Int) -> Unit) {
        startListeners += listener
    }

    /** Adds a rule about who may see which libraries and items (every rule must allow; the owner sees everything). */
    fun addAccessPolicy(policy: AccessPolicy) = core.access.add(policy)

    /** Lets paired devices choose who watches; every device request then needs the chooser's answer. */
    fun setDeviceViewers(viewers: com.ks.streamflix.server.domain.DeviceViewers) {
        check(core.deviceViewers == null) { "Only one plugin chooses who a device watches as" }
        core.deviceViewers = viewers
    }

    /** Tells clients which copy of this identity runs (phase 2, train C). */
    fun setServerInstance(instance: Long) {
        core.instance = instance
    }

    /** Adds a settings page for the owner at [path] (a route the plugin adds), labelled by the language-file key [labelKey]. */
    fun addAdminPage(labelKey: String, path: String) {
        core.adminPages += labelKey to path
    }

    /** Adds a browser page for every signed-in user at [path], labelled by the language-file key [labelKey]. */
    fun addPage(labelKey: String, path: String, visible: (List<com.ks.streamflix.api.Library>) -> Boolean = { true }) {
        core.pages += DashboardPage(labelKey, path, visible)
    }

    /** Adds a source of item details and images (merged by the core, served at `/api/v1/items/{id}/details` and `/image/…`). */
    fun addMetadataProvider(provider: MetadataProvider) = core.details.add(provider)

    /**
     * Lets exactly these [paths] (none under the API) answer on the home-network TLS listener, to
     * home addresses only, while [open] says so; `call.isHomeNetworkPage` is then true. The core
     * checks nothing else about who asks: the plugin does all of it.
     */
    fun openToHomeNetwork(paths: Set<String>, open: () -> Boolean) {
        require(paths.none { it.startsWith("/api/") }) { "The API has its own checks" }
        core.homeNetworkPages += HomeNetworkPages(paths, open)
    }

    /**
     * Lets these of the plugin's own API [routes] (`METHOD /api/v1/plugins/<id>/…`, with `{id}`,
     * `{name}` and `{file}` places) answer on the remote listener too, to paired devices allowed to
     * connect remotely. Nothing else of the plugin answers there. List only what a device needs to
     * browse and play; never administration.
     */
    fun openToRemote(vararg routes: String) = routes.forEach { addRemote(com.ks.streamflix.server.http.RemoteRoute(it)) }

    /**
     * The same for one [route] a player may ask without a credential, with a key in the address:
     * [device] says which device that `key` was made for, or null when it is none for this address.
     */
    fun openToRemote(route: String, device: suspend (values: List<String>, key: String?) -> Long?) =
        addRemote(com.ks.streamflix.server.http.RemoteRoute(route) { call, values -> device(values, call.request.queryParameters["key"]) })

    private fun addRemote(route: com.ks.streamflix.server.http.RemoteRoute) {
        requireOwn(route)
        core.remoteRoutes += route
    }

    private fun requireOwn(route: com.ks.streamflix.server.http.RemoteRoute) =
        require(route.template.startsWith("${com.ks.streamflix.api.ApiV1.BASE}/plugins/$pluginId/")) { "Only the plugin's own API: ${route.template}" }

    /**
     * Lets these of the plugin's own API [routes] (as [openToRemote]) answer on the browser listener
     * too, to a browser that signed in there. List only what playing in a browser needs.
     */
    fun openToBrowser(vararg routes: String) = routes.forEach { spec ->
        val route = com.ks.streamflix.server.http.RemoteRoute(spec)
        requireOwn(route)
        core.browserRoutes += route
    }

    /** Adds what "Stop remote access" turns off (phase 2, train D). */
    fun setRemoteSwitch(switch: RemoteSwitch) {
        core.remoteSwitches += switch
    }

    /** Called when the server stops; close what the plugin opened. */
    fun onStopped(listener: () -> Unit) {
        stopListeners += listener
    }

    /**
     * Adds HTTP routes. API routes go under `/api/v1/plugins/<id>/`; pages may use any path the core
     * does not. `authenticate(SESSION_AUTH)` (optional = true for pages) gives the signed-in user.
     */
    fun routes(block: Route.() -> Unit) {
        routes += block
    }
}

/** The name of the core's sign-in check for `authenticate(...)`. */
const val SESSION_AUTH = "session"

/**
 * The check of a paired device alone, whoever watches on it (`DevicePrincipal`): for the routes that
 * choose who watches.
 */
const val DEVICE_AUTH = "device"

/** Browsers share cookies between ports of one host, so a DEV build's server names its own. */
private val COOKIE_SUFFIX = if (System.getProperty("streamflix.variant") == "dev") "_dev" else ""

/** The cookie the browser pages keep the session token in. */
val SESSION_COOKIE = "sf_session$COOKIE_SUFFIX"

/** The browser pages' CSRF cookie (specs/plan-phase1-security.md). */
val CSRF_COOKIE = "sf_csrf$COOKIE_SUFFIX"

/** The cookie the browser pages keep the language choice in (empty or missing: follow the browser). */
val LANG_COOKIE = "sf_lang$COOKIE_SUFFIX"
