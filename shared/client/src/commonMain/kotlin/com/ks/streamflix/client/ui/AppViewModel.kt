package com.ks.streamflix.client.ui

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.isSong
import com.ks.streamflix.client.SongInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.Flags
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.client.AppClock
import com.ks.streamflix.client.Candidate
import com.ks.streamflix.client.FoundServer
import com.ks.streamflix.client.Search
import com.ks.streamflix.client.ServerEndpoints
import com.ks.streamflix.client.SystemClock
import com.ks.streamflix.client.TitledItems
import com.ks.streamflix.client.PairedServer
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.ServerCopies
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.playback.STILL_WATCHING_AFTER
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.playback.previousEpisode
import com.ks.streamflix.client.playback.episodeRun
import com.ks.streamflix.client.playback.nextEpisode
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.net.normaliseServer
import com.ks.streamflix.client.plugin.ClientPlugin
import com.ks.streamflix.client.plugin.InstalledPlugins
import com.ks.streamflix.client.plugin.PluginPage
import com.ks.streamflix.client.settings.LanguageChoice
import com.ks.streamflix.client.settings.LayoutMode
import com.ks.utility.theme.ThemeMode
import com.ks.utility.theme.ThemePreference
import com.ks.streamflix.client.settings.SavedServers
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.document.DocumentView
import com.ks.streamflix.client.document.PdfOpenResult
import com.ks.streamflix.client.document.PdfProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

private const val LOCAL_NETWORK_REFUSED = "client.error.localNetwork"
private const val SERVER_APP_ONLY = "client.error.serverAppOnly"

/** Whether [server] (scheme://host:port) is this computer itself. */
private fun isThisComputer(server: String): Boolean {
    val host = server.substringAfter("://").substringBefore("/").substringBeforeLast(":").trim('[', ']').lowercase()
    return host == "localhost" || host == "127.0.0.1" || host == "::1"
}
/** The key of the focused profile in [UiState.lastFocused]. */
private const val PROFILES_FOCUS = "profiles"

sealed interface Screen {
    data object Loading : Screen
    data object Connect : Screen
    data object SignIn : Screen
    /** Pairing with the chosen server by the PIN its owner reads out (phone and TV). */
    data object Pair : Screen
    /** Pairing with the server a QR code or pasted link names, once confirmed (phase 2, train B). */
    data class PairLink(val link: PairingLink) : Screen
    /** Who is watching: the profiles this paired device may use (phase 2, train B). */
    data object Profiles : Screen
    data object Home : Screen
    data class LibraryPage(val library: Library) : Screen
    /** One series of a series library: its episodes by season. */
    data class Series(val library: Library, val name: String) : Screen
    data class Detail(val item: Item) : Screen
    /** A file from a Documents library, read in the app (specs/plan-homehub.md, section 2). */
    data class Document(val item: Item, val view: com.ks.streamflix.client.document.DocumentView) : Screen

    /** One photo of a photo library, among the others it can step to. */
    data class Photo(val photos: List<Item>, val index: Int) : Screen
    /** A screen a plugin brings. */
    data class Page(val page: PluginPage) : Screen
    data class Playing(val item: Item, val request: PlayRequest) : Screen
    data object Settings : Screen
    /** The saved servers: switch, add or remove (phase 2, train B). */
    data object Servers : Screen
}

/** A saved server as the list shows it. */
data class ServerRow(val key: String, val name: String, val address: String, val signedIn: Boolean, val current: Boolean)

/** Whether the server is being looked for (specs/reconnect.md), or was not found in five tries. */
enum class ServerLink { OK, SEARCHING, LOST }

private const val GAVE_UP = "client.server.unable"

/** The page images an open PDF keeps (rendered at the shown width): small on a TV, low on memory. */
internal const val PDF_CACHE_TV: Long = 32L * 1024 * 1024
internal const val PDF_CACHE: Long = 64L * 1024 * 1024

private const val UNREACHABLE = "client.error.unreachable"

/** In place of a server's key: "Add a server" had the focus. */
const val ADD_SERVER = ""

/** A library on the home screen: what can be played now, and how many more are not available now. */
data class LibraryRow(val library: Library, val items: List<Item>, val unavailable: Int = 0)

/** A series and its episodes, in order. */
data class SeriesGroup(val name: String, val episodes: List<Item>)

/** The series of a series library, by name; each episode belongs to exactly one. */
fun groupSeries(items: List<Item>): List<SeriesGroup> = items
    .groupBy { it.series ?: it.title }
    .map { (name, episodes) -> SeriesGroup(name, episodes.sortedWith(compareBy({ it.season }, { it.episode }, { it.title }))) }
    .sortedBy { it.name.lowercase() }

data class UiState(
    val screen: Screen = Screen.Loading,
    val server: String? = null,
    val serverName: String? = null,
    val user: String? = null,
    val found: List<FoundServer> = emptyList(),
    val searching: Boolean = false,
    /** SF-023: the search for servers waits for the user's tap, because the system would ask for the local network first. */
    val searchNeedsAsking: Boolean = false,
    val busy: Boolean = false,
    /** A language-file key: a server error code or `client.*`. */
    val error: String? = null,
    val rows: List<LibraryRow> = emptyList(),
    val libraryItems: List<Item> = emptyList(),
    val resumeMs: Long? = null,
    /** Whether the item shown has been watched; null while unknown, or when the server does not say. */
    val watched: Boolean? = null,
    /** The episodes before and after the one shown. */
    val previousEpisode: Item? = null,
    val nextEpisode: Item? = null,
    val language: LanguageChoice = LanguageChoice.System,
    /** The theme choice; System default follows the OS. */
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** How library and series pages are laid out (grid of cards or list of rows). */
    val layout: LayoutMode = LayoutMode.Grid,
    /** SF-047: counts the "Check for updates" menu items; Settings then scrolls to its last section (App updates), at any window size. */
    val settingsToUpdates: Int = 0,
    /** SF-057: set when Help / tray "Check for updates" ran in a DEV build. */
    val devUpdateChecked: Boolean = false,
    /** The item that had focus on each screen, so going back restores it (D-pad). */
    val lastFocused: Map<String, Long> = emptyMap(),
    /** Bumped when the home screen is refreshed, so plugin sections reload. */
    val homeVersion: Int = 0,
    /** The profiles to choose from, on [Screen.Profiles]. */
    val profiles: List<Profile> = emptyList(),
    /** The profile whose PIN is being asked for, on [Screen.Profiles]. */
    val pinFor: Profile? = null,
    /** The name of the profile being watched as; null on a server without profiles. */
    val profile: String? = null,
    /** The active profile object (id, name, pin, avatar); null when none is selected. */
    val activeProfile: Profile? = null,
    /** This device's name on a server with profiles, where the administrator may change it. */
    val device: String? = null,
    /** The saved servers, on [Screen.Servers]. */
    val servers: List<ServerRow> = emptyList(),
    /** The server whose removal is being confirmed there. */
    val removing: ServerRow? = null,
    /** Where the focus is on [Screen.Servers]: a server's key or [ADD_SERVER]; and whether on its Remove button. */
    val serverFocus: String? = null,
    val focusRemove: Boolean = false,
    val link: ServerLink = ServerLink.OK,
    /** The saved server answers at its address with another ID: it must be paired again (SF-036). */
    val identityChanged: Boolean = false,
    /** The server did not answer a quick check (SF-038): shown at once, Play off, until it answers again. */
    val offline: Boolean = false,
)

/** The apps' state and navigation: one-way data flow, the screens only read [state] and call these functions. */
class AppViewModel(
    val host: PlatformHost,
    plugins: List<ClientPlugin>,
    /** Phase 2, train A: a server of another API version says which side to update. */
    private val trainA: Boolean = Trains.A,
    /** Phase 2, train B: a paired device chooses a viewing profile. */
    private val trainB: Boolean = Trains.B,
    /** Phase 2, train C: an older or a second running copy of a moved server is refused. */
    private val trainC: Boolean = Trains.C,
    /** Phase 2, train D (needs B): a saved server is found at home or away, at its signed addresses. */
    private val trainD: Boolean = Trains.D,
    private val clock: AppClock = SystemClock,
    /** Pairing by QR code or link (needs train B): off unless a build asks for it. */
    private val qr: Boolean = Flags.QR,
    /** Checks every few seconds that the server answers, and says so when it does not (SF-038). */
    private val watchServer: Boolean = false,
    /** Where a PDF is opened and its pages rendered, one at a time per document. */
    private val pdfDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    /** Where a library's list was scrolled to (see [scrollPlace]); declared first, the first screen may clear it. */
    private val scrollPlaces = mutableMapOf<String, Pair<Int, Int>>()
    val plugins = InstalledPlugins.install(plugins, host)
    private val settings = host.settings
    /** The saved theme choice (per OS user: the settings store is). */
    private val themePreference = ThemePreference({ settings.getString(SettingKeys.THEME) }, { settings.putString(SettingKeys.THEME, it) })
    internal val _state = MutableStateFlow(
        UiState(
            language = LanguageChoice.parse(settings.getString(SettingKeys.LANGUAGE)),
            theme = themePreference.mode,
            layout = LayoutMode.parse(settings.getString(SettingKeys.LAYOUT)),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val backStack = ArrayDeque<Screen>()
    var client: StreamflixClient? = null
        private set
    private var job: Job? = null
    /** Episodes in a row that ran into the next one without any input, for "Are you still watching?". */
    private var unattended = 0
    /** The player that asked for its next episode, while that is being prepared. */
    private var leaving: Screen.Playing? = null
    /** An item asked for from outside the app before the home screen was there. */
    private var asked: Long? = null
    /** A pairing link that came in while the app was still starting. */
    private var askedLink: PairingLink? = null
    /** The position and length last heard from the player. */
    private var heard = 0L to 0L

    /** The saved servers (phase 2, train B, in the apps that pair); null: one server, as before. */
    private val servers: SavedServers? = if (trainB && host.pairing != null) SavedServers(settings) else null
    /** True when the app keeps several paired servers. */
    val keepsSeveralServers: Boolean get() = servers != null

    /**
     * DEV auto-pairing (SF-056): another saved entry with the name of the server just paired, of another ID, is a leftover of an earlier
     * (or wrong) pairing of that test server; it goes, so the Servers list never shows the same name twice.
     */
    internal fun devForgetSameNameServers(name: String?, keepServerId: String?) {
        val list = servers ?: return
        if (name.isNullOrBlank()) return
        list.all().filter { it.serverId != keepServerId && it.name == name }.forEach { list.remove(it.key) }
    }
    /** What had the focus on each saved server's screens, while another one is shown. */
    private val focusOn = mutableMapOf<String, Map<String, Long>>()
    /** The songs the player moves through, and what their tags say, as [playQueue] was given them. */
    private var queue: List<Item> = emptyList()
    private var queueInfo: Map<Long, SongInfo> = emptyMap()
    /** Where playback just stopped, being saved. */
    private var saving: Job? = null
    /** Tells copies of a moved server apart (phase 2, train C, in the apps that pair); null: nothing to tell. */
    private val copies: ServerCopies? = host.pairing?.takeIf { trainC }?.let { ServerCopies(settings, host, it) }
    private var copyCheck: Job? = null
    /** The saved servers' signed addresses (train D); null: a server is tried only where the app has met it. */
    private val endpoints: ServerEndpoints? = servers?.takeIf { trainD }?.let { ServerEndpoints(it, clock) }
    /** Counts the searches, so that one cancelled does not report for the next. */
    private var searches = 0
    /** When the last search for a lost server ended. */
    private var searched: Long? = null
    private var listing: Job? = null
    /** The sections of an item's page still loading. */
    private val sectionJobs = mutableListOf<Job>()

    init {
        // An open PDF's renderer ends as soon as its screen goes (Back, another screen, another server).
        viewModelScope.launch { _state.map { it.screen }.distinctUntilChanged { a, b -> a === b }.collect(::closePdfUnlessShown) }
        if (watchServer) viewModelScope.launch {
            while (true) {
                clock.pause(Search.WATCH_MILLIS)
                runCatching { watchOnce() }
            }
        }
        servers?.let { list ->
            list.sync()
            list.current?.let { key -> this.plugins.serverListeners.forEach { runCatching { it.adopted(key) } } }
        }
        var server = settings.getString(SettingKeys.SERVER)
        val token = settings.getString(SettingKeys.TOKEN)
        val pairing = host.pairing
        // A server saved before pairing (plain HTTP) is not used again: the app finds and pairs it anew.
        if (pairing != null && server != null && !server.startsWith("https://")) {
            settings.putString(SettingKeys.SERVER, null)
            settings.putString(SettingKeys.TOKEN, null)
            server = null
        }
        val saved = servers?.let { list -> settings.getString(SettingKeys.SERVER_ID)?.let(list::byServerId) }
        if (servers == null) _state.update { it.copy(serverName = settings.getString(SettingKeys.SERVER_NAME)) }
        if (servers != null) pairing?.trustOnly(settings.getString(SettingKeys.SERVER_ID))
        else settings.getString(SettingKeys.SERVER_ID)?.let { pairing?.trust(it) }
        if (saved != null) {
            enter(saved.key)?.let(::start)
        } else if (server == null && !servers?.all().isNullOrEmpty()) {
            showServers(root = true)
        } else if (server == null) {
            show(Screen.Connect, root = true)
            discover()
        } else {
            val c = StreamflixClient(host.transport, server, token)
            client = c
            _state.update { it.copy(server = server, user = settings.getString(SettingKeys.USER)) }
            start(c)
        }
    }

    /** Opens the server [first] speaks to; where it cannot be, goes on from the screen that fits. */
    private fun start(first: StreamflixClient) {
        val started = work { open(first) }
        // With several servers, a later switch cancels this one and decides the screen itself.
        started.invokeOnCompletion { if (servers == null || job === started) leaveLoading() }
    }

    private suspend fun open(first: StreamflixClient) {
        val pairing = host.pairing
        val serverId = settings.getString(SettingKeys.SERVER_ID)
        val follows = follows(first)
        // A search asks for the home network's permission itself: away from home it is not needed.
        if (!follows) requireLocalNetwork()
        // Chosen but not paired yet: accept its key for the PIN step (pairing checks it).
        if (pairing != null && serverId == null) pairing.begin(first.server)
        val (c, info) = if (follows) first to search(first) else reach(first)
        if (serverId != null && copies != null) {
            if (!copies.accept(serverId, info.instance)) return refuseCopy("client.error.oldCopy")
            watchForCopies(c, serverId)
        }
        _state.update { it.copy(serverName = info.name) }
        c.serverKey?.let { servers?.rename(it, info.name) }
        if (servers == null) settings.putString(SettingKeys.SERVER_NAME, info.name)
        // The server may have been updated since this device paired with it.
        if (trainA) requireSameApi(info.apiVersion)
        if (follows) refreshEndpoints(c)
        // A failure is shown on the pairing screen; a refused token says this device was revoked.
        if (c.token == null) show(signInScreen(), root = true)
        else if (!askWho(c)) { c.libraries(); openHome() }
    }

    /** The server's answer to [first], or from another address kept for it (under the same pinned key). */
    private suspend fun reach(first: StreamflixClient): Pair<StreamflixClient, ServerInfo> {
        val key = first.serverKey
        val others = key?.let { servers?.get(it) }?.addresses.orEmpty().filter { it != first.server }
        var c = first
        var next = 0
        while (true) {
            try {
                val info = c.info()
                if (c !== first && key != null) {
                    client = c
                    servers?.reached(key, c.server)
                    _state.update { it.copy(server = c.server) }
                }
                return c to info
            } catch (e: ApiException) {
                if (e.status != 0 || next == others.size) throw e
                c = StreamflixClient(first.transport, others[next++], first.token, key)
            }
        }
    }

    // ---- At home and away (phase 2, train D) --------------------------------------------------------

    /** The pinned ID of the server [c] speaks to, when this device is paired with it; else null. */
    private fun pairedId(c: StreamflixClient): String? {
        if (host.pairing == null || c.token == null) return null
        return if (servers == null) settings.getString(SettingKeys.SERVER_ID) else c.serverKey?.let { servers.get(it) }?.serverId
    }

    /** Whether [c]'s server is followed to another address: one this device is paired with (specs/reconnect.md). */
    private fun follows(c: StreamflixClient) = pairedId(c) != null

    /**
     * Finds [c]'s server (specs/reconnect.md): the addresses kept for it, then what answers on the
     * home network with its ID, then (train D) those from outside, each over a connection that
     * sends nothing, the credential included, unless the other end proves the pinned key. [c] then
     * speaks to the address that answered, which is kept. Tries five times, 2, 4, 8 and 16 seconds
     * apart; then it gives up, and the app offers to pair again ([pairAgain]).
     */
    private suspend fun search(c: StreamflixClient): ServerInfo {
        val serverId = pairedId(c) ?: throw ApiException(0, UNREACHABLE)
        val pairing = host.pairing!!
        val key = c.serverKey
        // From here on the app's requests reach this key and no other, whatever the address.
        c.transport = pairing.transport(serverId)
        val search = ++searches
        var attempts = 0
        var pause = Search.FIRST_PAUSE_MILLIS
        try {
            // Asked once: a refusal leaves the addresses from outside.
            val atHome = host.allowLocalNetwork()
            while (true) {
                val saved = key?.let { servers?.get(it) }
                val kept = if (endpoints != null && saved != null) endpoints.candidates(saved)
                else (listOf(c.server) + saved?.addresses.orEmpty()).distinct().map { Candidate(it, home = true) }
                val known = kept.filter { atHome || !it.home }
                if (known.isEmpty() && !atHome) throw ApiException(0, LOCAL_NETWORK_REFUSED)
                // Signed lists (train D) say where home is, so a try there is brief.
                val homeConnect = if (endpoints != null) Search.HOME_CONNECT_MILLIS else Search.SAVED_CONNECT_MILLIS
                val homeRead = if (endpoints != null) Search.HOME_READ_MILLIS else Search.REMOTE_READ_MILLIS
                var found: Pair<Candidate, ServerInfo>? = null
                for (candidate in known.filter { it.home }) {
                    found = attempt(c, serverId, candidate, homeConnect, homeRead)
                    if (found != null) break
                }
                // The address may have changed: the server is asked for by its ID on the home network.
                if (found == null && atHome) {
                    val listed = runCatching { host.discover() }.getOrDefault(emptyList())
                    val answered = listed.filter { it.serverId == serverId }
                    // SF-036: a server answers at an address kept for this one, but with another ID: its key changed (a new data
                    // folder, a reinstall). The pinned connection can never trust it, so waiting gains nothing: say so at once.
                    val kept = known.map { hostAndPort(it.address) }.toSet()
                    if (answered.isEmpty() && listed.any { it.serverId.isNotEmpty() && it.serverId != serverId && hostAndPort(it.address) in kept }) {
                        if (search == searches) _state.update { it.copy(link = ServerLink.LOST, identityChanged = true) }
                        throw ApiException(0, GAVE_UP)
                    }
                    for (server in answered) {
                        found = attempt(c, serverId, Candidate(server.address, home = true), Search.REMOTE_CONNECT_MILLIS, Search.REMOTE_READ_MILLIS)
                        if (found != null) break
                    }
                }
                if (found == null) {
                    for (candidate in known.filter { !it.home }) {
                        found = attempt(c, serverId, candidate, Search.REMOTE_CONNECT_MILLIS, Search.REMOTE_READ_MILLIS)
                        if (found != null) break
                    }
                }
                if (found != null) {
                    val (candidate, info) = found
                    c.server = candidate.address
                    // Only a home address is remembered as one.
                    if (candidate.home) {
                        if (servers == null) settings.putString(SettingKeys.SERVER, candidate.address) else key?.let { servers.reached(it, candidate.address) }
                        if (client === c) _state.update { it.copy(server = candidate.address) }
                    }
                    if (search == searches) _state.update { it.copy(link = ServerLink.OK) }
                    return info
                }
                if (++attempts >= Search.ATTEMPTS) {
                    if (search == searches) _state.update { it.copy(link = ServerLink.LOST) }
                    throw ApiException(0, GAVE_UP)
                }
                if (search == searches) _state.update { it.copy(link = ServerLink.SEARCHING) }
                clock.pause(pause)
                pause *= 2
            }
        } finally {
            // Cancelled, or refused by the server: no search goes on.
            if (search == searches) _state.update { if (it.link == ServerLink.SEARCHING) it.copy(link = ServerLink.OK) else it }
        }
    }

    /**
     * SF-038: one quick look at the server on a screen that shows its content. No answer within
     * seconds is shown as offline (the cached home stays); an answer clears it and loads again.
     */
    private suspend fun watchOnce() {
        val c = client ?: return
        val serverId = pairedId(c) ?: return
        val now = _state.value
        if (now.link != ServerLink.OK || now.busy || now.screen is Screen.Playing) return
        if (now.screen in listOf(Screen.Connect, Screen.Pair, Screen.SignIn, Screen.Loading)) return
        val up = try {
            attempt(c, serverId, Candidate(c.server, home = true), Search.WATCH_CONNECT_MILLIS, Search.WATCH_READ_MILLIS) != null
        } catch (_: ApiException) {
            true // it answered, though not with a welcome
        }
        if (client !== c) return
        if (!up && !now.offline) _state.update { it.copy(offline = true) }
        if (up && now.offline) {
            _state.update { it.copy(offline = false) }
            reconnect()
        }
    }

    private fun hostAndPort(address: String) = address.substringAfter("://").trimEnd('/')

    /** One try of [candidate]: the server's answer, or null when it is not there. */
    private suspend fun attempt(c: StreamflixClient, serverId: String, candidate: Candidate, connectMillis: Int, readMillis: Int): Pair<Candidate, ServerInfo>? {
        val transport = host.pairing!!.probe(serverId, connectMillis, readMillis)
        val info = try {
            StreamflixClient(transport, candidate.address, c.token, c.serverKey).info()
        } catch (e: ApiException) {
            // The server itself answered: this device is revoked, or not allowed from outside.
            if (e.status == 401 || e.status == 403) throw e
            return null
        } catch (_: IllegalArgumentException) {
            // Something else answered in the server's place.
            return null
        }
        return if (info.serverId == serverId) candidate to info else null
    }

    /** [search] again, for a server already shown; false when what answered is an older copy of it. */
    private suspend fun findAgain(c: StreamflixClient): Boolean {
        // A search that is cancelled leaves the next failing request free to start another.
        val info = try {
            search(c)
        } catch (e: ApiException) {
            searched = clock.elapsed()
            throw e
        }
        searched = clock.elapsed()
        val serverId = pairedId(c) ?: return false
        _state.update { it.copy(serverName = info.name) }
        if (servers == null) settings.putString(SettingKeys.SERVER_NAME, info.name) else c.serverKey?.let { servers.rename(it, info.name) }
        if (copies != null) {
            if (!copies.accept(serverId, info.instance)) {
                refuseCopy("client.error.oldCopy")
                return false
            }
            watchForCopies(c, serverId)
        }
        refreshEndpoints(c)
        return true
    }

    /** Looks for the server again, then loads what is on screen. */
    private fun reconnect() {
        val c = client ?: return
        work {
            if (!findAgain(c) || client !== c) return@work
            when (val screen = _state.value.screen) {
                Screen.Home -> { loadRows(); _state.update { it.copy(homeVersion = it.homeVersion + 1) } }
                is Screen.LibraryPage -> { val items = c.items(screen.library.id); _state.update { it.copy(libraryItems = items) } }
                is Screen.Series -> { val items = c.items(screen.library.id); _state.update { it.copy(libraryItems = items) } }
                is Screen.Page -> screen.page.onForeground(this)
                Screen.Profiles -> reloadProfiles(c)
                else -> Unit
            }
        }
    }

    /** A request found no server: perhaps this device has left home, or come back. */
    private fun lostServer() {
        val c = client ?: return
        if (!follows(c) || _state.value.link != ServerLink.OK || _state.value.screen is Screen.Playing) return
        if (searched?.let { clock.elapsed() - it < Search.REST_MILLIS } == true) return
        reconnect()
    }

    /**
     * "Pair again with PIN", offered when the server was not found: the PIN screen, at the address
     * where its ID answers now, else the saved one. The new client carries no credential, and the
     * earlier pairing stays saved until the new one succeeds.
     */
    fun pairAgain() {
        val old = client ?: return
        val serverId = pairedId(old) ?: return
        work {
            val answers = if (host.allowLocalNetwork()) runCatching { host.discover() }.getOrDefault(emptyList()) else emptyList()
            val address = answers.firstOrNull { it.serverId == serverId }?.address ?: old.server
            leaveShown()
            kept = null
            client = StreamflixClient(host.transport, address)
            _state.update { it.copy(server = address, rows = emptyList(), libraryItems = emptyList(), link = ServerLink.OK, identityChanged = false) }
            show(Screen.Pair, root = true)
        }
    }

    /** "Try again". */
    fun retry() {
        val c = client ?: return
        if (!follows(c)) return refreshHome()
        _state.update { it.copy(link = ServerLink.OK) }
        reconnect()
    }

    /** Takes the server's newest signed addresses, over the pinned connection [c] uses. */
    private fun refreshEndpoints(c: StreamflixClient) {
        val kept = endpoints ?: return
        val key = c.serverKey ?: return
        if (c.token == null) return
        listing?.cancel()
        listing = viewModelScope.launch {
            val signed = try {
                c.endpoints()
            } catch (_: ApiException) {
                // A server without them, or out of reach: what is kept stays.
                return@launch
            } catch (_: IllegalArgumentException) {
                return@launch
            }
            servers?.get(key)?.let { kept.accept(it, signed) }
        }
    }

    /**
     * Looks, beside what the app is doing, whether another copy of [c]'s server runs too, or [c]'s
     * has become the older one; either way the app leaves it.
     */
    private fun watchForCopies(c: StreamflixClient, serverId: String) {
        val copies = copies ?: return
        copyCheck?.cancel()
        copyCheck = viewModelScope.launch {
            val info = try {
                c.info()
            } catch (_: ApiException) {
                return@launch
            }
            val problem = if (!copies.accept(serverId, info.instance)) {
                "client.error.oldCopy"
            } else {
                val saved = c.serverKey?.let { servers?.get(it) }?.addresses.orEmpty()
                if (!copies.another(serverId, info.instance, c.server, saved)) return@launch
                "client.error.twoCopies"
            }
            if (client !== c) return@launch
            job?.cancel()
            refuseCopy(problem)
        }
    }

    /** Leaves the server in use, saying why ([error]). The pairing stays, for when one copy is left. */
    private fun refuseCopy(error: String) {
        leaveShown()
        client = null
        kept = null
        asked = null
        _state.update {
            it.copy(rows = emptyList(), libraryItems = emptyList(), resumeMs = null, profile = null, activeProfile = null, profiles = emptyList(), pinFor = null, device = null, busy = false)
        }
        if (!servers?.all().isNullOrEmpty()) {
            showServers(root = true)
        } else {
            show(Screen.Connect, root = true)
            discover()
        }
        _state.update { it.copy(error = error) }
    }

    /** Just paired at the server's own screen: that copy is the one from now on. */
    private fun pairedWithCopy(c: StreamflixClient, serverId: String) {
        copies?.forget(serverId)
        watchForCopies(c, serverId)
    }

    private fun leaveLoading() {
        if (_state.value.screen != Screen.Loading) return
        val error = _state.value.error
        // Still paired (a refused token is removed above): a server that cannot be
        // reached now is no reason to pair again, so the home screen offers another try.
        show(if (settings.getString(SettingKeys.TOKEN) != null) Screen.Home else signInScreen(), root = true)
        _state.update { it.copy(error = error) }
    }

    // ---- Navigation -------------------------------------------------------------------------------

    private fun show(screen: Screen, root: Boolean = false) {
        if (root) backStack.clear() else backStack.addLast(_state.value.screen)
        _state.update { it.copy(screen = screen, error = null) }
        if (screen != Screen.Loading) askedLink?.let { askedLink = null; show(Screen.PairLink(it)) }
    }

    /** The server in use while another is being chosen: kept until the new one is paired or signed in. */
    private class Kept(val client: StreamflixClient, val serverName: String?, val depth: Int)
    private var kept: Kept? = null

    /** Goes back one screen; false at the first screen (the app then closes or does nothing). */
    fun back(): Boolean {
        if ((_state.value.screen as? Screen.Page)?.page?.onBack() == true) return true
        // Back from a removal's question returns to the servers.
        if (_state.value.screen == Screen.Servers && _state.value.removing != null) {
            keepServer()
            return true
        }
        // Back from a profile's PIN returns to the profiles, or to Settings when the PIN was asked from its profile drop-down (nothing changed).
        if (_state.value.screen == Screen.Profiles && _state.value.pinFor != null) {
            _state.update { it.copy(pinFor = null, error = null) }
            if (!pinFromSettings) return true
            pinFromSettings = false
        }
        val previous = backStack.removeLastOrNull() ?: return backFromOrphan()
        _state.update { it.copy(screen = previous, error = null) }
        if (previous == Screen.Servers) _state.update { it.copy(servers = serverRows(), removing = null) }
        // Back out of choosing another server: the one in use is as it was.
        kept?.takeIf { backStack.size <= it.depth }?.let { old ->
            job?.cancel()
            client = old.client
            kept = null
            // The server tried meanwhile is not trusted any more.
            old.client.serverKey?.let { key -> servers?.get(key) }?.let { host.pairing?.trustOnly(it.serverId) }
            _state.update { it.copy(server = old.client.server, serverName = old.serverName, busy = false) }
        }
        if (previous == Screen.Home) refreshHome()
        return true
    }

    /**
     * SF-074: a file's page or reader with nothing behind it (opened from outside, or the stack lost) must not close the app
     * on Back: it goes to the file's library list (home under it), else to home.
     */
    private fun backFromOrphan(): Boolean {
        val item = when (val screen = _state.value.screen) {
            is Screen.Detail -> screen.item
            is Screen.Document -> screen.item
            else -> return false
        }
        show(Screen.Home, root = true)
        val library = _state.value.rows.firstOrNull { it.library.id == item.libraryId }?.library
        if (library != null) openLibrary(library) else refreshHome()
        return true
    }

    fun openPage(page: PluginPage) {
        show(Screen.Page(page))
        page.onOpen(this)
    }

    /**
     * [page] cannot show [library] (the server has no API for it): the core's grid takes its place,
     * and Back goes where it would have gone from the page.
     */
    fun showPlainLibrary(page: PluginPage, library: Library) {
        val c = client ?: return
        if ((_state.value.screen as? Screen.Page)?.page !== page) return
        _state.update { it.copy(screen = Screen.LibraryPage(library), libraryItems = emptyList(), error = null) }
        work { _state.update { it.copy(libraryItems = c.items(library.id)) } }
    }

    /** A page's request through [from] was refused: a revoked device goes back to pairing, as everywhere else. */
    fun pageFailed(failure: ApiException, from: StreamflixClient? = null) {
        // An answer from a server no longer shown says nothing about the one that is.
        if (from?.serverKey != null && from !== client) return
        if (failure.status == 401) unpaired()
        if (failure.status == 0 && failure.code == UNREACHABLE) lostServer()
        if (failure.code == ProfilesApi.SELECT_ERROR) client?.let(::profileEnded)
    }

    /** Where a library's list was scrolled to, by the screen's key: the first item in view and how far into it (SF-095). Not state: scrolling must not redraw. */
    fun scrollPlace(screenKey: String): Pair<Int, Int>? = scrollPlaces[screenKey]
    fun rememberScroll(screenKey: String, index: Int, offset: Int) { scrollPlaces[screenKey] = index to offset }

    fun rememberFocus(screenKey: String, itemId: Long) = _state.update { it.copy(lastFocused = it.lastFocused + (screenKey to itemId)) }

    // ---- Connecting and signing in ----------------------------------------------------------------

    /**
     * Looks for servers. SF-023: started by itself ([userAsked] false) it never raises the system's
     * local network question: where that is not yet allowed it explains and waits for "Find servers",
     * so the Connect screen and "enter address" stay usable.
     */
    fun discover(userAsked: Boolean = false) {
        if (!userAsked && !host.localNetworkAllowed()) {
            _state.update { it.copy(searching = false, searchNeedsAsking = true, found = emptyList()) }
            return
        }
        _state.update { it.copy(searching = true, searchNeedsAsking = false) }
        viewModelScope.launch {
            if (!host.allowLocalNetwork()) {
                _state.update { it.copy(searching = false, error = LOCAL_NETWORK_REFUSED) }
                return@launch
            }
            _state.update { if (it.error == LOCAL_NETWORK_REFUSED) it.copy(error = null) else it }
            val found = runCatching { host.discover() }.getOrDefault(emptyList())
            var refreshed = false
            servers?.let { list ->
                val port = if (host.isDev) com.ks.streamflix.api.DiscoveryApi.DEV_PORT else com.ks.streamflix.api.DiscoveryApi.PORT
                // SF-064: a saved server follows its one discovered address. Two copies with one ID
                // (a moved server whose old copy still runs) are never chosen between here: the
                // connection refuses them (client.error.twoCopies), so the saved address stays.
                val single = found.filter { it.serverId.isNotEmpty() }.groupBy({ it.serverId }, { it.address }).filterValues { it.distinct().size == 1 }
                for (f in found) {
                    if (f.serverId !in single) continue
                    val saved = list.byServerId(f.serverId) ?: continue
                    val addr = normaliseServer(f.address, port, "https") ?: continue
                    if (saved.address != addr) {
                        list.reached(saved.key, addr)
                        if (saved.key == list.current && _state.value.server != addr) {
                            _state.update { it.copy(server = addr) }
                        }
                        if (client?.serverKey == saved.key && host.pairing != null) {
                            val currentClient = client!!
                            client = StreamflixClient(host.pairing!!.transport(saved.serverId), addr, currentClient.token, saved.key)
                                .apply { profileSession = currentClient.profileSession }
                        }
                        refreshed = true
                    }
                }
            }
            _state.update { s ->
                s.copy(
                    found = found,
                    searching = false,
                    servers = if (refreshed || s.screen == Screen.Servers) serverRows() else s.servers,
                )
            }
        }
    }

    private suspend fun requireLocalNetwork() {
        if (!host.allowLocalNetwork()) throw ApiException(0, LOCAL_NETWORK_REFUSED)
    }

    /** Where to sign in: the PIN (paired devices) or the name and password (the desktop window). */
    private fun signInScreen(): Screen = if (host.pairing != null) Screen.Pair else Screen.SignIn

    /**
     * The server found at [address] is one already paired (it proves its pinned key there): it is
     * opened without pairing again, and remembered at that address.
     */
    private suspend fun openSaved(serverId: String, address: String): Boolean {
        val list = servers ?: return false
        val pairing = host.pairing ?: return false
        val saved = list.byServerId(serverId)?.takeIf { list.credential(it.key) != null } ?: return false
        val info = try {
            StreamflixClient(pairing.transport(saved.serverId), address).info()
        } catch (_: ApiException) {
            return false
        }
        if (copies?.accept(saved.serverId, info.instance) == false) throw ApiException(0, "client.error.oldCopy")
        list.reached(saved.key, address)
        open(opening(saved.key) ?: return false)
        return true
    }

    /**
     * SF-045: an input refused on the screen ends whatever an earlier attempt was still doing (a connection that waits for its
     * timeout would answer later and replace this message, or leave the spinner on), then says why.
     */
    private var workRound = 0
    private var pairJob: Job? = null
    private var connectingServer: String? = null
    private var connectingExpectedServerId: String? = null

    private fun refuse(code: String) {
        job?.cancel()
        workRound++
        connectingServer = null
        connectingExpectedServerId = null
        _state.update { it.copy(error = code, busy = false) }
    }

    fun connect(address: String) = connect(address, expectedServerId = null)

    internal fun connect(address: String, expectedServerId: String? = null) {
        val port = if (host.isDev) com.ks.streamflix.api.DiscoveryApi.DEV_PORT else com.ks.streamflix.api.DiscoveryApi.PORT
        val pairing = host.pairing
        val server = normaliseServer(address, port, if (pairing != null) "https" else "http") ?: return refuse("client.error.address")
        // SF-025: the server app has no pairing and speaks plain HTTP, which a paired server never answers;
        // it reaches only its own computer. Say so instead of "can't reach the server".
        if (pairing == null && !host.isTv && !isThisComputer(server)) return refuse(SERVER_APP_ONLY)
        // SF-068: an address sent twice in a row keeps the connection already in progress.
        if (job?.isActive == true && connectingServer == server && connectingExpectedServerId == expectedServerId) return
        val c = StreamflixClient(host.transport, server)
        connectingServer = server
        connectingExpectedServerId = expectedServerId
        work {
            try {
                requireLocalNetwork()
                pairing?.begin(server)
                val info = c.info()
                // A server from before pairing has no key to pin: it needs an update first.
                if (pairing != null && info.serverId.isEmpty()) throw ApiException(0, "client.error.oldServer")
                requireSameApi(info.apiVersion)
                // A DEV app never reads or changes a production server's data (specs/dev-variant.md).
                if (host.isDev && !info.dev) throw ApiException(0, "client.error.devOnly")
                // SF-034, SF-062: an automatic DEV pairing names its server for this attempt only.
                expectedServerId?.let { if (info.serverId != it) throw ApiException(0, "client.error.devPair") }
                if (info.setupNeeded) throw ApiException(0, "client.error.setupNeeded")
                if (openSaved(info.serverId, server)) return@work
                client = c
                // While another server is in use, nothing is forgotten until this one is paired or signed in.
                // With several servers the saved settings stay with the one in use until another is paired.
                if (kept == null && servers?.all().isNullOrEmpty()) {
                    settings.putString(SettingKeys.SERVER, server)
                    settings.putString(SettingKeys.SERVER_ID, null)
                    settings.putString(SettingKeys.TOKEN, null)
                    forgetProfile()
                }
                _state.update { it.copy(server = server, serverName = info.name) }
                show(signInScreen())
            } finally {
                if (connectingServer == server && connectingExpectedServerId == expectedServerId) {
                    connectingServer = null
                    connectingExpectedServerId = null
                }
            }
        }
    }

    /** Refuses a server of another API version, saying (train A) whether the app or the server is the older. */
    private fun requireSameApi(apiVersion: Int) {
        if (apiVersion == ApiV1.VERSION) return
        val which = when {
            !trainA -> "client.error.version"
            apiVersion > ApiV1.VERSION -> "client.error.updateApp"
            else -> "client.error.updateServer"
        }
        throw ApiException(0, which)
    }

    /** The name this device pairs under: the one typed last, else its own. */
    val deviceName: String get() = settings.getString(SettingKeys.DEVICE_NAME) ?: host.pairing?.deviceName.orEmpty()

    /**
     * Pairs with the chosen server using the [pin] shown on the server computer (phone and TV), under
     * [name] (the device's own name when left empty).
     */
    fun pair(pin: String, name: String = deviceName) {
        val c = client ?: return
        val pairing = host.pairing ?: return
        if (!pin.matches(Regex("[0-9]{4}"))) return refuse("client.error.pin")
        // A PIN sent twice in a row (Enter twice) is one pairing: the second finds the first still running. Not the general
        // busy flag: a PIN sent just after the connection answered must not be dropped while that flag settles.
        if (pairJob?.isActive == true) return
        pairJob = work {
            requireLocalNetwork()
            pairing.begin(c.server)
            val chosen = name.trim().take(64).ifEmpty { pairing.deviceName }
            // With several servers the exchange carries no earlier credential, and is not tied to an earlier key.
            val paired = pairing.pair(if (servers != null) StreamflixClient(host.transport, c.server) else c, pin, chosen)
            settings.putString(SettingKeys.DEVICE_NAME, chosen.takeIf { it != pairing.deviceName })
            val now = if (servers != null) {
                keep(paired, c.server) ?: return@work
            } else {
                c.token = paired.credential
                leaveKept(c)
                settings.putString(SettingKeys.SERVER, c.server)
                settings.putString(SettingKeys.SERVER_ID, paired.serverId)
                settings.putString(SettingKeys.TOKEN, paired.credential)
                settings.putString(SettingKeys.SERVER_NAME, paired.serverName)
                _state.update { it.copy(serverName = paired.serverName) }
                c
            }
            pairedWithCopy(now, paired.serverId)
            if (!askWho(now)) openHome()
        }
    }

    // ---- Navigation / Automatic pairing ---------------------------------------------------------

    // ---- Pairing by QR code or link (phase 2, train B) --------------------------------------------

    /** Phones and desktop clients pair from a link; a TV, which cannot scan, keeps the PIN. */
    val pairsByLink: Boolean get() = trainB && qr && host.pairing != null && !host.isTv

    /**
     * Takes a pairing link, scanned (the camera app opens it) or pasted. Nothing is contacted: the
     * owner of this device confirms first, because a link can come from anywhere.
     */
    fun openPairingLink(text: String) {
        if (!pairsByLink) return
        val link = PairingLink.parse(text, host.isDev) ?: return _state.update { it.copy(error = "client.qr.link") }
        val screen = _state.value.screen
        if (screen == Screen.Loading) {
            askedLink = link
            return
        }
        if (screen is Screen.PairLink) {
            // Not while the one before is pairing.
            if (!_state.value.busy) _state.update { it.copy(screen = Screen.PairLink(link), error = null) }
            return
        }
        (screen as? Screen.Playing)?.let { playbackStopped(it.item, heard.first, heard.second) }
        job?.cancel()
        show(Screen.PairLink(link))
    }

    /** Pairs with the confirmed link's server, under [name] (the device's own name when left empty). */
    fun pairByLink(name: String = deviceName) {
        val link = (_state.value.screen as? Screen.PairLink)?.link ?: return
        val pairing = host.pairing ?: return
        if (_state.value.busy) return
        work {
            requireLocalNetwork()
            val chosen = name.trim().take(64).ifEmpty { pairing.deviceName }
            val linked = pairing.pairLink(link, chosen) { server ->
                requireSameApi(server.apiVersion)
                // A DEV app never reads or changes a production server's data (specs/dev-variant.md).
                if (host.isDev && !server.dev) throw ApiException(0, "client.error.devOnly")
            }
            if (servers != null) {
                settings.putString(SettingKeys.DEVICE_NAME, chosen.takeIf { it != pairing.deviceName })
                val now = keep(linked.paired, linked.address, link.addresses.map { "https://$it" }) ?: return@work
                pairedWithCopy(now, linked.paired.serverId)
                if (!askWho(now)) openHome()
                return@work
            }
            val c = StreamflixClient(host.transport, linked.address, linked.paired.credential)
            // The server in use, if any, is left only now that the new one is paired.
            val old = client
            if (kept == null && old?.token != null) kept = Kept(old, _state.value.serverName, 0)
            settings.putString(SettingKeys.DEVICE_NAME, chosen.takeIf { it != pairing.deviceName })
            client = c
            leaveKept(c)
            forgetProfile()
            settings.putString(SettingKeys.SERVER, linked.address)
            settings.putString(SettingKeys.SERVER_ID, linked.paired.serverId)
            settings.putString(SettingKeys.TOKEN, linked.paired.credential)
            _state.update { it.copy(server = linked.address, serverName = linked.paired.serverName) }
            pairedWithCopy(c, linked.paired.serverId)
            if (!askWho(c)) openHome()
        }
    }

    fun signIn(name: String, password: String) {
        val c = client ?: return
        work {
            val session = c.signIn(name, password)
            leaveKept(c)
            settings.putString(SettingKeys.SERVER, c.server)
            settings.putString(SettingKeys.TOKEN, session.token)
            settings.putString(SettingKeys.USER, session.user.name)
            _state.update { it.copy(user = session.user.name) }
            openHome()
        }
    }

    /** The new server [current] is in use: signs out of the one kept until now and drops what it showed. */
    private fun leaveKept(current: StreamflixClient) {
        val old = kept ?: return
        kept = null
        if (old.client !== current) viewModelScope.launch { old.client.signOut() }
        forgetOutside()
        settings.putString(SettingKeys.SERVER_ID, null)
        settings.putString(SettingKeys.USER, null)
        forgetProfile()
        scrollPlaces.clear()
        _state.update { it.copy(user = null, rows = emptyList(), lastFocused = emptyMap()) }
    }

    fun signOut() {
        kept = null
        forgetOutside()
        val c = client
        // The request is made with the credential the client still holds.
        viewModelScope.launch { c?.signOut() }
        dropCredential()
        forgetProfile()
        _state.update { it.copy(user = null, rows = emptyList()) }
        show(signInScreen(), root = true)
    }

    // ---- Viewing profiles (phase 2, train B) --------------------------------------------------------

    /** Shows who may be watching, for a paired device on a server with profiles; false where there is nothing to ask. */
    private suspend fun askWho(c: StreamflixClient): Boolean {
        if (!trainB || !c.isDevice) return false
        val list = c.profiles() ?: return false
        pinFromSettings = false
        _state.update { it.copy(profiles = list.profiles, device = list.device, pinFor = null, profile = null, activeProfile = null, rows = emptyList()) }
        show(Screen.Profiles, root = true)
        return true
    }

    /** Another profile, from the home screen or Settings; Back returns to where it was asked from. */
    fun switchProfile() {
        val c = client ?: return
        work {
            val list = c.profiles() ?: return@work
            _state.update { it.copy(profiles = list.profiles, device = list.device, pinFor = null) }
            show(Screen.Profiles)
        }
    }

    fun chooseProfile(profile: Profile) {
        rememberFocus(PROFILES_FOCUS, profile.id)
        pinFromSettings = false
        if (profile.pin) _state.update { it.copy(pinFor = profile, error = null) } else watchAs(profile, null)
    }

    /** The PIN screen was opened from Settings' profile drop-down: Back returns there unchanged. */
    private var pinFromSettings = false

    /**
     * Settings' profile drop-down (specs/settings-page.md): another profile switches to it as "Who’s watching?" does; one with a PIN asks
     * for it first on the PIN screen and switches only when the server accepts it. The active profile changes nothing.
     */
    fun chooseProfileInSettings(profile: Profile) {
        if (profile.id == _state.value.activeProfile?.id) return
        rememberFocus(PROFILES_FOCUS, profile.id)
        if (profile.pin) {
            pinFromSettings = true
            _state.update { it.copy(pinFor = profile, error = null) }
            show(Screen.Profiles)
        } else {
            watchAs(profile, null)
        }
    }

    /** The PIN of the profile being asked for. */
    fun enterPin(pin: String) {
        val profile = _state.value.pinFor ?: return
        if (pin.length < ProfilesApi.PIN_MIN) return _state.update { it.copy(error = "profiles.error.pinFormat") }
        watchAs(profile, pin)
    }

    /** The profile chosen last on this device, where the focus starts. */
    val lastProfile: Long? get() = settings.getString(SettingKeys.PROFILE)?.toLongOrNull()

    private fun watchAs(profile: Profile, pin: String?) {
        val c = client ?: return
        work {
            val chosen = try {
                c.selectProfile(profile.id, pin)
            } catch (e: ApiException) {
                // The administrator changed what this device may use: show what it may now.
                if (e.code == "profiles.error.notAllowed" || e.code == "profiles.error.pinNeeded") {
                    val list = c.profiles()
                    val profiles = list?.profiles.orEmpty()
                    _state.update { s -> s.copy(profiles = profiles, device = list?.device, pinFor = profiles.firstOrNull { it.id == profile.id && it.pin }) }
                }
                throw e
            }
            // Another viewer than last time: nothing of theirs stays on screen or outside the app.
            if (lastProfile != null && lastProfile != chosen.id) {
                forgetOutside()
                scrollPlaces.clear()
                _state.update { it.copy(lastFocused = it.lastFocused.filterKeys { key -> key == PROFILES_FOCUS }) }
            }
            if (servers == null) settings.putString(SettingKeys.PROFILE, chosen.id.toString())
            else c.serverKey?.let { servers.chooseProfile(it, chosen.id) }
            pinFromSettings = false
            _state.update { it.copy(profile = chosen.name, activeProfile = chosen, pinFor = null, rows = emptyList()) }
            openHome()
        }
    }

    /** The server ended the profile session (idle, a restart, or the administrator's change): choose again. */
    private fun profileEnded(c: StreamflixClient) {
        if (!trainB || client !== c || _state.value.screen == Screen.Profiles || _state.value.screen is Screen.PairLink) return
        job?.cancel()
        c.profileSession = null
        pinFromSettings = false
        _state.update { it.copy(rows = emptyList(), pinFor = null, profile = null, activeProfile = null, busy = false) }
        show(Screen.Profiles, root = true)
        viewModelScope.launch { reloadProfiles(c) }
    }

    private suspend fun reloadProfiles(c: StreamflixClient) {
        try {
            val list = c.profiles()
            if (client === c) _state.update { it.copy(profiles = list?.profiles.orEmpty(), device = list?.device) }
        } catch (e: ApiException) {
            if (client !== c) return
            if (e.status == 401) unpaired() else _state.update { it.copy(error = e.code) }
        }
    }

    /** Asks for this device's name and profiles again, for Settings (its profile drop-down); a server out of reach leaves the ones shown. */
    fun refreshDeviceName() {
        val c = client ?: return
        if (_state.value.profile == null) return
        viewModelScope.launch {
            try {
                val list = c.profiles()
                if (client === c && list != null) {
                    _state.update { s ->
                        val updated = s.activeProfile?.let { cur -> list.profiles.firstOrNull { it.id == cur.id } } ?: s.activeProfile
                        s.copy(device = list.device, activeProfile = updated, profile = updated?.name ?: s.profile, profiles = list.profiles)
                    }
                }
            } catch (_: ApiException) {
            }
        }
    }

    private fun forgetProfile() {
        if (servers == null) settings.putString(SettingKeys.PROFILE, null)
        else client?.serverKey?.let { servers.chooseProfile(it, null) }
        client?.profileSession = null
        _state.update { it.copy(profile = null, activeProfile = null, profiles = emptyList(), pinFor = null, device = null) }
    }

    /** Chooses another server: among the saved ones when there are any (several servers), else a new one. */
    fun changeServer() {
        val currentScreen = _state.value.screen
        // From the search for a server: it stops, and does not pull the screen back.
        if (currentScreen == Screen.Loading && _state.value.link == ServerLink.SEARCHING) {
            val several = !servers?.all().isNullOrEmpty()
            if (several) showServers(root = true) else addServer()
            job?.cancel()
            return
        }
        val serverList = servers
        // SF-063: leaving PIN/Pair/Sign-in via Change server pops out of pairing so Back returns Home (never back to PIN).
        if ((currentScreen == Screen.Pair || currentScreen is Screen.PairLink || currentScreen == Screen.SignIn) && !serverList?.all().isNullOrEmpty()) {
            val hadHome = backStack.contains(Screen.Home)
            kept?.let { old ->
                job?.cancel()
                client = old.client
                kept = null
                old.client.serverKey?.let { key -> serverList.get(key) }?.let { host.pairing?.trustOnly(it.serverId) }
                _state.update { it.copy(server = old.client.server, serverName = old.serverName, busy = false) }
            }
            backStack.clear()
            if (hadHome) backStack.addLast(Screen.Home)
            val focus = client?.serverKey ?: serverList.current
            _state.update { it.copy(screen = Screen.Servers, error = null, servers = serverRows(), removing = null, serverFocus = focus, focusRemove = false) }
            if (!_state.value.searching && host.localNetworkAllowed()) discover(userAsked = false)
            return
        }
        if (!servers?.all().isNullOrEmpty()) showServers() else addServer()
    }

    /** Finds or types a new server. The one in use stays until the other is paired or signed in; Back returns to it. */
    fun addServer() {
        if (_state.value.screen == Screen.Servers) _state.update { it.copy(serverFocus = ADD_SERVER, focusRemove = false) }
        val current = client
        if (current != null && kept == null) kept = Kept(current, _state.value.serverName, backStack.size)
        show(Screen.Connect)
        discover()
    }

    // ---- Several servers (phase 2, train B) ---------------------------------------------------------

    private fun serverRows(): List<ServerRow> = servers?.let { list ->
        list.all().map { ServerRow(it.key, it.name ?: it.address, it.address, list.credential(it.key) != null, it.key == list.current) }
    }.orEmpty()

    private fun showServers(root: Boolean = false) {
        val focus = client?.serverKey ?: servers?.current
        _state.update { it.copy(servers = serverRows(), removing = null, serverFocus = focus, focusRemove = false) }
        if (_state.value.screen != Screen.Servers) show(Screen.Servers, root)
        if (!_state.value.searching && host.localNetworkAllowed()) discover(userAsked = false)
    }

    /**
     * Makes the saved server [key] the one in use: a client pinned to its key alone, with its own
     * credential, profile and remembered focus. Nothing of the server before comes along.
     */
    private fun enter(key: String): StreamflixClient? {
        val list = servers ?: return null
        val pairing = host.pairing ?: return null
        val server = list.get(key) ?: return null
        val old = kept?.client ?: client
        val moving = old?.serverKey != key
        if (moving) {
            scrollPlaces.clear()
            old?.serverKey?.let { focusOn[it] = _state.value.lastFocused }
            // Its streams end there, once the place reached is saved; the pairing stays.
            val last = saving
            if (old?.profileSession != null) viewModelScope.launch { last?.join(); old.endProfileSession() }
            leaveShown()
        }
        kept = null
        asked = null
        list.use(key)
        pairing.trustOnly(server.serverId)
        val c = StreamflixClient(pairing.transport(server.serverId), server.address, list.credential(key), key)
        client = c
        _state.update {
            it.copy(
                server = server.address, serverName = server.name, user = server.user, rows = emptyList(), libraryItems = emptyList(),
                resumeMs = null, profile = null, activeProfile = null, profiles = emptyList(), pinFor = null, device = null, removing = null, link = ServerLink.OK,
                lastFocused = if (moving) focusOn[key].orEmpty() else it.lastFocused,
            )
        }
        return c
    }

    /** Stops what was still loading for the server shown, and lets the plugins forget it. */
    private fun leaveShown() {
        sectionJobs.forEach { it.cancel() }
        sectionJobs.clear()
        plugins.serverListeners.forEach { runCatching { it.switched() } }
    }

    /** Keeps the server just paired with, at [address], and opens it: the others stay as they are. */
    private fun keep(paired: PairedServer, address: String, others: List<String> = emptyList()): StreamflixClient? {
        val list = servers ?: return null
        // Paired again: what was handed outside for the earlier pairing goes.
        list.byServerId(paired.serverId)?.let { forgetOutside(it.key) }
        return opening(list.save(paired.serverId, address, paired.serverName, paired.credential, others).key)
    }

    /** [enter] from within the running job, which goes on to open the server. */
    private fun opening(key: String): StreamflixClient? {
        val next = enter(key) ?: return null
        show(Screen.Loading, root = true)
        val here = job
        here?.invokeOnCompletion { if (job === here) leaveLoading() }
        return next
    }

    /** Shows the saved server [key], with no pairing unless it was signed out or revoked there; then [item], if any. */
    fun switchServer(key: String, item: Long? = null) {
        val c = client
        if (c?.serverKey == key && kept == null && c.token != null && _state.value.rows.isNotEmpty()) {
            show(Screen.Home, root = true)
            asked = item
            work { loadRows(); _state.update { it.copy(homeVersion = it.homeVersion + 1) }; asked?.let { openFromOutside(it) } }
            return
        }
        val next = enter(key) ?: return
        asked = item
        show(Screen.Loading, root = true)
        start(next)
    }

    /** Asks before the saved server [key] is removed. */
    fun askRemoveServer(key: String) {
        val row = serverRows().firstOrNull { it.key == key } ?: return
        _state.update { it.copy(removing = row, serverFocus = key, focusRemove = true) }
    }

    fun keepServer() = _state.update { it.copy(removing = null) }

    /** Forgets the server in question, its credential and what it showed; no other server is touched. */
    fun removeServer() {
        val list = servers ?: return
        val pairing = host.pairing ?: return
        val row = _state.value.removing ?: return
        val server = list.get(row.key) ?: return keepServer()
        val inUse = row.key == (kept?.client ?: client)?.serverKey || row.key == list.current
        // Signed out there where it can be reached, over its own pinned connection only.
        list.credential(server.key)?.let { credential ->
            val there = StreamflixClient(pairing.transport(server.serverId), server.address, credential, server.key)
            there.profileSession = client?.takeIf { it.serverKey == server.key }?.profileSession
            viewModelScope.launch { there.signOut() }
        }
        forgetOutside(server.key)
        focusOn.remove(server.key)
        copies?.forget(server.serverId)
        val at = _state.value.servers.indexOfFirst { it.key == server.key }
        if (inUse) {
            job?.cancel()
            leaveShown()
            client = null
            kept = null
            asked = null
        }
        list.remove(server.key)
        val left = serverRows()
        if (inUse) {
            scrollPlaces.clear()
            pairing.trustOnly(null)
            _state.update {
                it.copy(
                    server = null, serverName = null, user = null, rows = emptyList(), libraryItems = emptyList(), lastFocused = emptyMap(),
                    profile = null, activeProfile = null, profiles = emptyList(), pinFor = null, device = null, busy = false,
                )
            }
        }
        val next = left.getOrNull(at.coerceIn(0, maxOf(0, left.lastIndex)))?.key
        _state.update { it.copy(servers = left, removing = null, serverFocus = next, focusRemove = false) }
        if (left.isEmpty()) {
            show(Screen.Connect, root = true)
            discover()
        } else if (inUse) show(Screen.Servers, root = true)
    }

    fun chooseLanguage(choice: LanguageChoice) {
        settings.putString(SettingKeys.LANGUAGE, choice.saved)
        _state.update { it.copy(language = choice) }
    }

    /** Applies at once (the state feeds the theme) and is saved. */
    fun chooseTheme(mode: ThemeMode) {
        themePreference.set(mode)
        _state.update { it.copy(theme = mode) }
    }

    /** Switches library and series screens between grid and list, and saves the choice. */
    fun chooseLayout(mode: LayoutMode) {
        settings.putString(SettingKeys.LAYOUT, mode.saved)
        _state.update { it.copy(layout = mode) }
    }

    fun openSettings() = show(Screen.Settings)

    /** The menu's "Check for updates": Settings, scrolled to App updates so that the result is seen. */
    fun openSettingsAtUpdates() {
        if (_state.value.screen != Screen.Settings) show(Screen.Settings)
        _state.update { it.copy(settingsToUpdates = it.settingsToUpdates + 1, devUpdateChecked = host.isDev || it.devUpdateChecked) }
    }

    /** The server of this window was renamed here: its new name is shown at once. */
    fun serverRenamed(name: String) = _state.update { it.copy(serverName = name) }

    /** The search page, over the screen shown; nothing in an app without one. */
    fun openSearch() { plugins.searchPage?.let { openPage(it()) } }

    // ---- Browsing ---------------------------------------------------------------------------------

    private suspend fun openHome() {
        loadRows()
        // After pairing too: the addresses are there before the device leaves home.
        client?.let(::refreshEndpoints)
        show(Screen.Home, root = true)
        _state.update { it.copy(homeVersion = it.homeVersion + 1) }
        asked?.let { openFromOutside(it) }
    }

    /**
     * Opens the page of the item with [itemId], asked for from outside the app (the TV's Watch Next
     * row): at once on a screen of a signed-in app, else when the home screen is there.
     */
    fun openFromOutside(itemId: Long, server: String? = null) {
        // An entry of another saved server: that one first, if it can still be used.
        if (servers != null && server != null && server != client?.serverKey) {
            if (servers.get(server) == null || servers.credential(server) == null) return
            (_state.value.screen as? Screen.Playing)?.let { playbackStopped(it.item, heard.first, heard.second) }
            switchServer(server, itemId)
            return
        }
        val c = client
        val screen = _state.value.screen
        if (c?.token == null || screen == Screen.Loading || screen == Screen.Connect || screen == Screen.SignIn || screen == Screen.Pair || screen == Screen.Profiles || screen is Screen.PairLink) {
            asked = itemId
            return
        }
        asked = null
        // Already playing or showing it: nothing to do.
        if ((screen as? Screen.Playing)?.item?.id == itemId || (screen as? Screen.Detail)?.item?.id == itemId) return
        viewModelScope.launch {
            try {
                val item = c.item(itemId)
                if (client !== c || c.token == null) return@launch
                // Something else is playing: leave it first, saved where it was last heard.
                (_state.value.screen as? Screen.Playing)?.let { playbackStopped(it.item, heard.first, heard.second) }
                openItem(item)
            } catch (e: ApiException) {
                if (e.status == 401 && client === c) unpaired()
                else if (trainB && e.code == ProfilesApi.SELECT_ERROR) { asked = itemId; profileEnded(c) }
                else _state.update { it.copy(error = e.code) }
            }
        }
    }

    /** Drops what the app handed outside: with several servers only what is [server]'s. */
    private fun forgetOutside(server: String? = client?.serverKey) {
        if (server == client?.serverKey) asked = null
        // A server not paired yet has handed nothing out.
        if (servers != null && server == null) return
        plugins.signOutListeners.forEach { runCatching { it(server) } }
    }

    /** The credential of the server in use goes: signed out, or refused there. */
    private fun dropCredential() {
        if (servers == null) settings.putString(SettingKeys.TOKEN, null)
        else client?.serverKey?.let(servers::forgetCredential)
    }

    fun refreshHome() {
        work { loadRows(); _state.update { it.copy(homeVersion = it.homeVersion + 1) } }
    }

    private suspend fun loadRows() {
        val c = client ?: return
        // Home rows show what can be played now; a library page lists the rest, marked unavailable.
        // A library with no file to show (no folder, or only empty folders) is not shown until its first file is scanned.
        val rows = c.libraries().mapNotNull { library ->
            val (now, later) = c.items(library.id).partition { item -> item.available }
            if (now.isEmpty() && later.isEmpty()) return@mapNotNull null
            // Songs and episodes show the title the metadata gives, not the file's name.
            LibraryRow(library, if (library.kind == LibraryKind.SHOWS) now else TitledItems.of(c, now), later.size)
        }
        _state.update { it.copy(rows = rows, link = ServerLink.OK) }
    }

    fun openLibrary(library: Library) {
        val c = client ?: return
        plugins.libraryPages.firstNotNullOfOrNull { it(library) }?.let { return openPage(it) }
        _state.update { it.copy(libraryItems = emptyList()) }
        show(Screen.LibraryPage(library))
        work { _state.update { it.copy(libraryItems = c.items(library.id)) } }
    }

    fun openSeries(library: Library, name: String) {
        val c = client ?: return
        // From the home screen the library's items are not loaded yet.
        if (_state.value.libraryItems.none { it.libraryId == library.id }) _state.update { it.copy(libraryItems = emptyList()) }
        show(Screen.Series(library, name))
        work { _state.update { it.copy(libraryItems = c.items(library.id)) } }
    }

    /**
     * The app came back to the front: what is on screen is loaded again, so films added, or drives
     * connected, meanwhile show without leaving the screen.
     */
    fun onForeground() {
        plugins.foregroundListeners.forEach { it() }
        val c = client ?: return
        if (_state.value.busy) return
        // Looked for again: the device or the server may have moved while the app was away.
        if (follows(c)) {
            if (_state.value.screen !is Screen.Playing) reconnect()
            return
        }
        if (copies != null && c.token != null) settings.getString(SettingKeys.SERVER_ID)?.let { watchForCopies(c, it) }
        when (val screen = _state.value.screen) {
            Screen.Home -> refreshHome()
            is Screen.LibraryPage -> work { _state.update { it.copy(libraryItems = c.items(screen.library.id)) } }
            is Screen.Series -> work { _state.update { it.copy(libraryItems = c.items(screen.library.id)) } }
            is Screen.Page -> screen.page.onForeground(this)
            Screen.Profiles -> viewModelScope.launch { reloadProfiles(c) }
            else -> Unit
        }
    }

    fun openItem(item: Item) {
        val c = client ?: return
        val among = listedWith(item)
        plugins.itemPages.firstNotNullOfOrNull { it(item, among) }?.let { return openPage(it) }
        if (item.kind == ItemKind.PHOTO) {
            openPhoto(item)
            return
        }
        // A song has no page of its own: it plays, under its tags' title with its artist and album. A server
        // that cannot say what the song's tags are (older than this) shows the page as before.
        if (item.kind == ItemKind.SONG) {
            viewModelScope.launch {
                val entry = runCatching { c.song(item.id) }.getOrNull()
                if (client !== c) return@launch
                if (entry == null) { openDetail(c, item); return@launch }
                val song = item.copy(title = entry.title)
                playQueue(song, listOf(song), mapOf(song.id to SongInfo(entry.artist, entry.album)))
            }
            return
        }
        openDetail(c, item)
    }

    private fun openDetail(c: StreamflixClient, item: Item) {
        forgetDetail()
        show(Screen.Detail(item))
        viewModelScope.launch { loadResume(c, item) }
        loadNeighbours(c, item)
        sectionJobs.removeAll { it.isCompleted }
        plugins.detailSections.forEach { section -> sectionJobs += viewModelScope.launch { runCatching { section.load(c, item) } } }
    }

    /** The items on screen with [item]: its library's page, else its library's row on the home screen. */
    private fun listedWith(item: Item): List<Item> = _state.value.let { s ->
        s.libraryItems.takeIf { all -> all.any { it.id == item.id } } ?: s.rows.firstOrNull { it.library.id == item.libraryId }?.items
    }.orEmpty()

    /** A photo opens on its own, among the library's photos that can be shown now. */
    private fun openPhoto(item: Item) {
        val photos = listedWith(item).filter { it.kind == ItemKind.PHOTO && it.available }.ifEmpty { listOf(item) }
        show(Screen.Photo(photos, photos.indexOfFirst { it.id == item.id }.coerceAtLeast(0)))
    }

    /** The photo [step] places on, around from the last to the first; Back still returns to the grid. */
    fun stepPhoto(step: Int) {
        _state.update { state ->
            val screen = state.screen as? Screen.Photo ?: return@update state
            state.copy(screen = screen.copy(index = (screen.index + step).mod(screen.photos.size)))
        }
    }

    private suspend fun loadResume(c: StreamflixClient, item: Item) {
        val resume = plugins.resumeProviders.firstNotNullOfOrNull { runCatching { it(c, item) }.getOrNull() }
        val watched = runCatching { plugins.watched?.isWatched(c, item) }.getOrNull()
        if (shows(c, item)) _state.update { it.copy(resumeMs = resume?.takeIf { ms -> ms > 0 }, watched = watched) }
    }

    /** Whether [item]'s page, on [c]'s server, is the one shown. */
    /** Whether [item]'s page is the one shown, or the one under the player, which follows it from episode to episode. */
    private fun shows(c: StreamflixClient, item: Item): Boolean {
        val screen = _state.value.screen
        val page = screen as? Screen.Detail ?: (backStack.lastOrNull() as? Screen.Detail).takeIf { screen is Screen.Playing }
        return client?.serverKey == c.serverKey && page?.item?.id == item.id
    }

    private fun forgetDetail() = _state.update { it.copy(resumeMs = null, watched = null, previousEpisode = null, nextEpisode = null) }

    private fun loadNeighbours(c: StreamflixClient, item: Item) {
        if (item.kind != ItemKind.EPISODE) return
        viewModelScope.launch {
            val items = runCatching { c.items(item.libraryId) }.getOrNull() ?: return@launch
            if (shows(c, item)) _state.update { it.copy(previousEpisode = previousEpisode(items, item), nextEpisode = nextEpisode(items, item)) }
        }
    }

    /** Shows [episode]'s page in place of the one shown, so Back leads where it led before. */
    fun openEpisode(episode: Item) {
        val c = client ?: return
        val shown = (_state.value.screen as? Screen.Detail)?.item ?: return
        _state.update { s -> s.copy(lastFocused = s.lastFocused.mapValues { if (it.value == shown.id) episode.id else it.value }) }
        // The buttons stay while the new page loads, so a remote keeps its place on them.
        _state.update { it.copy(screen = Screen.Detail(episode), resumeMs = null, watched = it.watched?.let { false }, error = null) }
        viewModelScope.launch { loadResume(c, episode) }
        loadNeighbours(c, episode)
        sectionJobs.removeAll { it.isCompleted }
        plugins.detailSections.forEach { section -> sectionJobs += viewModelScope.launch { runCatching { section.load(c, episode) } } }
    }

    /** Ticks or clears "Watched" on the page shown. */
    fun setWatched(item: Item, watched: Boolean) {
        val c = client ?: return
        val state = plugins.watched ?: return
        viewModelScope.launch {
            try {
                state.set(c, item, watched)
                loadResume(c, item)
            } catch (e: ApiException) {
                if (e.status == 401 && client === c) unpaired() else if (shows(c, item)) _state.update { it.copy(error = e.code) }
            }
        }
    }

    /** Plays [item] from [startMs]: in the app's own player, or in another player through a stream link. */
    /**
     * Plays the song [item] where it stopped, with [songs] (an album, a folder, a playlist) as the
     * player's queue; [info] is what their tags say.
     */
    fun playQueue(item: Item, songs: List<Item>, info: Map<Long, SongInfo> = emptyMap()) {
        val c = client ?: return
        queue = songs
        queueInfo = info
        viewModelScope.launch {
            val resume = plugins.resumeProviders.firstNotNullOfOrNull { runCatching { it(c, item) }.getOrNull() }
            if (client === c) play(item, resume?.coerceAtLeast(0) ?: 0)
        }
    }

    fun play(item: Item, startMs: Long = 0) {
        val c = client ?: return
        if (_state.value.offline) return
        unattended = 0
        heard = startMs to 0L
        if (item.kind == ItemKind.DOCUMENT && (com.ks.streamflix.client.document.previewedInApp(item.container) || com.ks.streamflix.client.document.isPdf(item.container))) {
            openDocument(c, item)
        } else if (host.hasPlayer && item.kind != ItemKind.DOCUMENT) {
            work { show(Screen.Playing(item, playRequest(c, item, startMs))) }
        } else {
            work { if (!host.openExternally(c.streamLink(item.id))) throw ApiException(0, cannotOpenError(item.kind)) }
        }
    }

    /**
     * A TXT, MD, CSV, DOCX or XLSX file is fetched and read in the app; an old DOC or XLS, or one over
     * the preview limit, is not fetched and says why (its Open file button still hands it to the system).
     */
    private fun openDocument(c: StreamflixClient, item: Item) {
        when {
            com.ks.streamflix.client.document.isPdf(item.container) -> openPdf(c, item)
            com.ks.streamflix.client.document.isLegacyOffice(item.container) ->
                show(Screen.Document(item, com.ks.streamflix.client.document.DocumentView.Legacy))
            item.size > com.ks.streamflix.client.document.PREVIEW_MAX_BYTES ->
                show(Screen.Document(item, com.ks.streamflix.client.document.DocumentView.TooLarge))
            else -> work {
                val bytes = c.document(item.id)
                val view = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    com.ks.streamflix.client.document.readDocumentView(bytes, "${item.title}.${item.container}")
                }
                show(Screen.Document(item, view))
            }
        }
    }

    /** The PDF shown now, closed as soon as its screen is no longer the one shown. */
    private var pdf: com.ks.streamflix.client.document.PdfSession? = null

    /**
     * A PDF is fetched and opened with the OS's renderer only now, never at the app's start; its pages
     * are rendered as they come into view (specs/plan-homehub.md, section 2). A PDF that cannot be
     * opened says why, with its Open button for the system's viewer.
     */
    private fun openPdf(c: StreamflixClient, item: Item) {
        val opener = host.pdf
        when {
            opener == null -> show(Screen.Document(item, DocumentView.PdfFailed(PdfProblem.UNAVAILABLE)))
            item.size > com.ks.streamflix.client.document.PREVIEW_MAX_BYTES -> show(Screen.Document(item, DocumentView.TooLarge))
            else -> work {
                val open: suspend () -> PdfOpenResult = {
                    val bytes = c.document(item.id)
                    kotlinx.coroutines.withContext(pdfDispatcher) { runCatching { opener.open(bytes) }.getOrElse { PdfOpenResult.Failed(PdfProblem.BROKEN) } }
                }
                val view = when (val opened = open()) {
                    is PdfOpenResult.Failed -> DocumentView.PdfFailed(opened.problem)
                    is PdfOpenResult.Opened -> {
                        val session = com.ks.streamflix.client.document.PdfSession(opened.pages, if (host.isTv) PDF_CACHE_TV else PDF_CACHE, pdfDispatcher, open)
                        // Asked for and left before it opened: nothing stays open.
                        if (client !== c) { session.close(); return@work }
                        DocumentView.Pdf(session)
                    }
                }
                show(Screen.Document(item, view))
                if (view is DocumentView.Pdf) {
                    pdf?.takeIf { it !== view.session }?.close()
                    pdf = view.session
                }
            }
        }
    }

    /** Closes the open PDF's renderer when [screen] is not its screen (on Windows that ends its process). */
    private fun closePdfUnlessShown(screen: Screen) {
        val open = pdf ?: return
        if ((screen as? Screen.Document)?.view.let { it is DocumentView.Pdf && it.session === open }) return
        open.close()
    }

    internal fun clearForTest() = onCleared()

    override fun onCleared() {
        plugins.closeListeners.forEach { it() }
        pdf?.close()
        pdf = null
        super.onCleared()
    }

    /** The system's own viewer, for a document the app does not read or could not. */
    fun openDocumentElsewhere(item: Item) {
        val c = client ?: return
        if (_state.value.offline) return
        work { if (!host.openExternally(c.streamLink(item.id))) throw ApiException(0, cannotOpenError(item.kind)) }
    }

    private suspend fun playRequest(c: StreamflixClient, item: Item, startMs: Long, convert: Boolean = false): PlayRequest {
        // A pinned player is never given a server it has no key for.
        val pins = if (host.pinnedPlayback) {
            // With several servers, the key of the very server being played from.
            val key = if (servers != null) c.serverKey?.let { servers.get(it) }?.serverId else settings.getString(SettingKeys.SERVER_ID)
            setOf(key ?: throw ApiException(0, "client.error.unpaired"))
        } else emptySet()
        val url = if (host.playerSendsHeaders) c.streamUrl(item.id) else c.streamLink(item.id)
        var request = PlayRequest(url, c.authHeaders, item.title, startMs, serverPins = pins, convert = convert)
        // A decorator may refuse with a reason the user should see (the server is busy, no FFmpeg).
        plugins.playDecorators.forEach { d -> request = d(c, item, request) }
        request = request.copy(item = item)
        if (host.hasPlayer && item.isSong) {
            // The player knows a song by its queue, even one of a single song.
            val songs = queue.takeIf { all -> all.any { it.id == item.id } }
            request = request.copy(episodes = songs ?: listOf(item), songs = if (songs == null) emptyMap() else queueInfo)
        }
        // For the player's Previous and Next. Without the list the video still plays.
        if (host.hasPlayer && item.kind == ItemKind.EPISODE) {
            val items = try { c.items(item.libraryId) } catch (e: ApiException) { emptyList() }
            request = request.copy(episodes = episodeRun(items, item))
        }
        return request
    }

    /**
     * The player could not play [item]. A format this device cannot play is asked for once more,
     * converted by the server, from [positionMs]; true when that is being done.
     */
    fun playbackFailed(item: Item, positionMs: Long, problem: PlaybackProblem): Boolean {
        val c = client ?: return false
        val playing = _state.value.screen as? Screen.Playing ?: return false
        if (problem == PlaybackProblem.NETWORK && follows(c)) return playElsewhere(c, item, playing, positionMs)
        if (!host.pinnedPlayback || problem != PlaybackProblem.FORMAT || playing.request.convert) return false
        // Without the transcode plugin's answer the same file would come back, and fail again.
        if (host.deviceProfile == null) return false
        work {
            var request = playRequest(c, item, positionMs.coerceAtLeast(playing.request.startMs), convert = true)
            // What was carried over from the episode before stays with the new try.
            playing.request.guide?.let { old ->
                request = request.copy(guide = request.guide?.copy(skipIntroOnce = old.skipIntroOnce, askStillWatching = old.askStillWatching))
            }
            if (_state.value.screen === playing) _state.update { it.copy(screen = Screen.Playing(item, request), error = null) }
        }
        return true
    }

    /**
     * The player lost the server: it is looked for, and playback goes on from [positionMs] at the
     * address that answers, with the same pinned key. A new try that fails where it started is not
     * repeated.
     */
    private fun playElsewhere(c: StreamflixClient, item: Item, playing: Screen.Playing, positionMs: Long): Boolean {
        val old = playing.request
        if (old.attempt > 0 && positionMs <= old.startMs + 5_000) return false
        work {
            try {
                if (!findAgain(c) || _state.value.screen !== playing) return@work
                var request = playRequest(c, item, positionMs.coerceAtLeast(old.startMs), convert = old.convert).copy(attempt = old.attempt + 1)
                old.guide?.let { was ->
                    request = request.copy(guide = request.guide?.copy(skipIntroOnce = was.skipIntroOnce, askStillWatching = was.askStillWatching))
                }
                if (_state.value.screen === playing) _state.update { it.copy(screen = Screen.Playing(item, request), error = null) }
            } catch (e: ApiException) {
                // Refused: the device was revoked.
                if (e.status == 401) throw e
                // Not found, or it cannot be played from there: leave the player, saying why.
                if (_state.value.screen === playing) back()
                _state.update { it.copy(error = e.code) }
            }
        }
        return true
    }

    /**
     * The player of [item] moves on to its next episode ([com.ks.streamflix.client.playback.PlayGuide.next]):
     * [item] counts as watched to its end, and the next one takes the player's place, so Back leads
     * to where it led before (the next episode's page, when it came from [item]'s page).
     */
    fun playNext(item: Item, durationMs: Long, viewer: Viewer) {
        val c = client ?: return
        val playing = _state.value.screen as? Screen.Playing ?: return
        if (playing.item.id != item.id || leaving === playing) return
        val next = playing.request.guide?.next ?: return
        leaving = playing
        unattended = if (viewer.interacted) 0 else unattended + 1
        val ask = unattended >= STILL_WATCHING_AFTER
        if (ask) unattended = 0
        work {
            // Before the next request: stopping also ends this episode's conversion on the server.
            plugins.playbackListeners.forEach { runCatching { it.stopped(c, item, durationMs, durationMs) } }
            try {
                val request = playRequest(c, next, 0)
                if (_state.value.screen !== playing) return@work
                val guided = request.copy(guide = request.guide?.copy(skipIntroOnce = viewer.skippedIntro, askStillWatching = ask))
                heard = 0L to 0L
                _state.update { it.copy(screen = Screen.Playing(next, guided), error = null) }
                movedOn(c, item, next)
                plugins.playbackListeners.forEach { runCatching { it.started(c, next) } }
            } catch (e: ApiException) {
                // The next episode cannot be played: leave the player, saying why.
                if (_state.value.screen === playing) back()
                throw e
            }
        }
    }

    /**
     * The player moves from [item] to [to], the episode before or after it, from its beginning:
     * [item] is saved where it was left, or as watched to its end ([watched]).
     */
    fun skipTo(item: Item, to: Item, positionMs: Long, durationMs: Long, watched: Boolean = false) {
        val c = client ?: return
        val playing = _state.value.screen as? Screen.Playing ?: return
        if (playing.item.id != item.id || leaving === playing) return
        // The one before or after, or one chosen in the player's list.
        if (to.id == item.id || playing.request.episodes.none { it.id == to.id }) return
        leaving = playing
        unattended = 0
        work {
            val left = if (watched) durationMs else positionMs
            plugins.playbackListeners.forEach { runCatching { it.stopped(c, item, left, durationMs) } }
            try {
                val request = playRequest(c, to, 0)
                if (_state.value.screen !== playing) return@work
                heard = 0L to 0L
                _state.update { it.copy(screen = Screen.Playing(to, request), error = null) }
                movedOn(c, item, to)
                plugins.playbackListeners.forEach { runCatching { it.started(c, to) } }
            } catch (e: ApiException) {
                if (_state.value.screen === playing) back()
                throw e
            }
        }
    }

    /** The screens behind the player follow it from [from] to [to]: its page, and the D-pad's focus. */
    private fun movedOn(c: StreamflixClient, from: Item, to: Item) {
        _state.update { s -> s.copy(lastFocused = s.lastFocused.mapValues { if (it.value == from.id) to.id else it.value }) }
        if ((backStack.lastOrNull() as? Screen.Detail)?.item?.id != from.id) return
        backStack[backStack.lastIndex] = Screen.Detail(to)
        forgetDetail()
        viewModelScope.launch { loadResume(c, to) }
        loadNeighbours(c, to)
        plugins.detailSections.forEach { section -> viewModelScope.launch { runCatching { section.load(c, to) } } }
    }

    fun runAction(index: Int, item: Item) {
        val c = client ?: return
        val action = plugins.itemActions.getOrNull(index) ?: return
        work { action.run(c, item) }
    }

    fun playbackProgress(item: Item, positionMs: Long, durationMs: Long) {
        val c = client ?: return
        heard = positionMs to durationMs
        viewModelScope.launch {
            plugins.playbackListeners.forEach { listener ->
                // Signed out meanwhile: nothing more is told, so nothing is handed outside again.
                if (client !== c || c.token == null) return@launch
                val failure = runCatching { listener.progress(c, item, positionMs, durationMs) }.exceptionOrNull()
                // Refused while playing: this device was revoked (or its user removed). Stop at once,
                // not when the player's buffer runs out.
                if (failure is ApiException && failure.status == 401 && client === c) unpaired()
                if (failure is ApiException && failure.code == ProfilesApi.SELECT_ERROR) profileEnded(c)
            }
        }
    }

    /** The server no longer accepts this device (or session): back to pairing (or sign-in), saying why. */
    private fun unpaired() {
        if (client?.token == null) return
        job?.cancel()
        client?.token = null
        // Pairing again is not tied to the earlier key.
        client?.transport = host.transport
        forgetOutside()
        forgetProfile()
        dropCredential()
        _state.update { it.copy(rows = emptyList(), busy = false) }
        show(signInScreen(), root = true)
        if (host.pairing != null) _state.update { it.copy(error = "client.error.unpaired") }
    }

    fun playbackStopped(item: Item, positionMs: Long, durationMs: Long) {
        val c = client ?: return
        // Left while the next episode was being prepared: this one is already saved.
        val moving = leaving?.let { it === _state.value.screen } == true
        if (moving) job?.cancel()
        back()
        if (moving) {
            viewModelScope.launch { loadResume(c, item) }
            return
        }
        // Saved first, then the item's page asks again, so Resume shows where playback stopped.
        saving = viewModelScope.launch {
            plugins.playbackListeners.forEach { runCatching { it.stopped(c, item, positionMs, durationMs) } }
            loadResume(c, item)
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /** Runs [block] with the busy flag; a failure becomes the error shown on the current screen. */
    private fun work(block: suspend () -> Unit): Job {
        job?.cancel()
        // SF-044: a cancelled earlier job ends later than this one starts; its `finally` must not clear this job's busy flag.
        val round = ++workRound
        _state.update { it.copy(busy = true, error = null) }
        return viewModelScope.launch {
            var lost = false
            try {
                block()
            } catch (e: ApiException) {
                var code = e.code
                if (e.status == 401 && _state.value.screen != signInScreen() && client?.token != null) {
                    // Revoked on the server, or its user removed: pair again (or sign in, on the desktop).
                    dropCredential()
                    forgetOutside()
                    forgetProfile()
                    if (host.pairing != null) {
                        client?.token = null
                        client?.transport = host.transport
                    }
                    show(signInScreen(), root = true)
                    if (host.pairing != null) code = "client.error.unpaired"
                }
                val c = client
                if (trainB && c != null && code == ProfilesApi.SELECT_ERROR) profileEnded(c) else _state.update { it.copy(error = code) }
                lost = e.status == 0 && code == UNREACHABLE
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // SF-040: an address that is not one (999.1.1.1, a bad port) must say so, not end the app or leave nothing on screen.
                // SF-044: also an Error (not only an Exception): it would end this scope and leave the screen with no message.
                _state.update { it.copy(error = UNREACHABLE) }
            } finally {
                if (round == workRound) _state.update { it.copy(busy = false) }
            }
            if (lost) lostServer()
        }.also { job = it }
    }
}

/** SF-074: the words for "nothing could open it" follow what the item is: a video has a player, a document or photo an app. */
internal fun cannotOpenError(kind: ItemKind): String = when (kind) {
    ItemKind.DOCUMENT, ItemKind.PHOTO -> "client.error.noApp"
    ItemKind.MOVIE, ItemKind.EPISODE, ItemKind.VIDEO, ItemKind.SONG, ItemKind.MUSIC_VIDEO -> "client.error.noPlayer"
}

/** SF-074: only these have audio and subtitle tracks to choose. */
internal fun hasTracks(kind: ItemKind): Boolean = kind != ItemKind.DOCUMENT && kind != ItemKind.PHOTO
