package com.ks.streamflix.client.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.client.FoundServer
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.client.PlaybackProblem
import com.ks.streamflix.client.playback.STILL_WATCHING_AFTER
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.net.normaliseServer
import com.ks.streamflix.client.plugin.ClientPlugin
import com.ks.streamflix.client.plugin.InstalledPlugins
import com.ks.streamflix.client.plugin.PluginPage
import com.ks.streamflix.client.settings.LanguageChoice
import com.ks.streamflix.client.settings.SettingKeys
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val LOCAL_NETWORK_REFUSED = "client.error.localNetwork"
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
    /** One photo of a photo library, among the others it can step to. */
    data class Photo(val photos: List<Item>, val index: Int) : Screen
    /** A screen a plugin brings. */
    data class Page(val page: PluginPage) : Screen
    data class Playing(val item: Item, val request: PlayRequest) : Screen
    data object Settings : Screen
}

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
    val busy: Boolean = false,
    /** A language-file key: a server error code or `client.*`. */
    val error: String? = null,
    val rows: List<LibraryRow> = emptyList(),
    val libraryItems: List<Item> = emptyList(),
    val resumeMs: Long? = null,
    val language: LanguageChoice = LanguageChoice.System,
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
    /** This device's name on a server with profiles, where the administrator may change it. */
    val device: String? = null,
)

/** The apps' state and navigation: one-way data flow, the screens only read [state] and call these functions. */
class AppViewModel(
    val host: PlatformHost,
    plugins: List<ClientPlugin>,
    /** Phase 2, train A: a server of another API version says which side to update. */
    private val trainA: Boolean = Trains.A,
    /** Phase 2, train B: a paired device chooses a viewing profile. */
    private val trainB: Boolean = Trains.B,
) : ViewModel() {
    val plugins = InstalledPlugins.install(plugins, host)
    private val settings = host.settings
    private val _state = MutableStateFlow(UiState(language = LanguageChoice.parse(settings.getString(SettingKeys.LANGUAGE))))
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

    init {
        var server = settings.getString(SettingKeys.SERVER)
        val token = settings.getString(SettingKeys.TOKEN)
        val pairing = host.pairing
        // A server saved before pairing (plain HTTP) is not used again: the app finds and pairs it anew.
        if (pairing != null && server != null && !server.startsWith("https://")) {
            settings.putString(SettingKeys.SERVER, null)
            settings.putString(SettingKeys.TOKEN, null)
            server = null
        }
        settings.getString(SettingKeys.SERVER_ID)?.let { pairing?.trust(it) }
        if (server == null) {
            show(Screen.Connect, root = true)
            discover()
        } else {
            val c = StreamflixClient(host.transport, server, token)
            client = c
            _state.update { it.copy(server = server, user = settings.getString(SettingKeys.USER)) }
            val serverId = settings.getString(SettingKeys.SERVER_ID)
            work {
                requireLocalNetwork()
                // Chosen but not paired yet: accept its key for the PIN step (pairing checks it).
                if (pairing != null && serverId == null) pairing.begin(server)
                val info = c.info()
                _state.update { it.copy(serverName = info.name) }
                // The server may have been updated since this device paired with it.
                if (trainA) requireSameApi(info.apiVersion)
                // A failure is shown on the pairing screen; a refused token says this device was revoked.
                if (token == null) show(signInScreen(), root = true)
                else if (!askWho(c)) { c.libraries(); openHome() }
            }.also { j ->
                j.invokeOnCompletion {
                    if (_state.value.screen == Screen.Loading) {
                        val error = _state.value.error
                        // Still paired (a refused token is removed above): a server that cannot be
                        // reached now is no reason to pair again, so the home screen offers another try.
                        show(if (settings.getString(SettingKeys.TOKEN) != null) Screen.Home else signInScreen(), root = true)
                        _state.update { it.copy(error = error) }
                    }
                }
            }
        }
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
        // Back from a profile's PIN returns to the profiles.
        if (_state.value.screen == Screen.Profiles && _state.value.pinFor != null) {
            _state.update { it.copy(pinFor = null, error = null) }
            return true
        }
        val previous = backStack.removeLastOrNull() ?: return false
        _state.update { it.copy(screen = previous, error = null) }
        // Back out of choosing another server: the one in use is as it was.
        kept?.takeIf { backStack.size <= it.depth }?.let { old ->
            job?.cancel()
            client = old.client
            kept = null
            _state.update { it.copy(server = old.client.server, serverName = old.serverName, busy = false) }
        }
        if (previous == Screen.Home) refreshHome()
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

    /** A page's request was refused: a revoked device goes back to pairing, as everywhere else. */
    fun pageFailed(failure: ApiException) {
        if (failure.status == 401) unpaired()
        if (failure.code == ProfilesApi.SELECT_ERROR) client?.let(::profileEnded)
    }

    fun rememberFocus(screenKey: String, itemId: Long) = _state.update { it.copy(lastFocused = it.lastFocused + (screenKey to itemId)) }

    // ---- Connecting and signing in ----------------------------------------------------------------

    fun discover() {
        _state.update { it.copy(searching = true) }
        viewModelScope.launch {
            if (!host.allowLocalNetwork()) {
                _state.update { it.copy(searching = false, error = LOCAL_NETWORK_REFUSED) }
                return@launch
            }
            _state.update { if (it.error == LOCAL_NETWORK_REFUSED) it.copy(error = null) else it }
            val found = runCatching { host.discover() }.getOrDefault(emptyList())
            _state.update { it.copy(found = found, searching = false) }
        }
    }

    private suspend fun requireLocalNetwork() {
        if (!host.allowLocalNetwork()) throw ApiException(0, LOCAL_NETWORK_REFUSED)
    }

    /** Where to sign in: the PIN (paired devices) or the name and password (the desktop window). */
    private fun signInScreen(): Screen = if (host.pairing != null) Screen.Pair else Screen.SignIn

    fun connect(address: String) {
        val port = if (host.isDev) com.ks.streamflix.api.DiscoveryApi.DEV_PORT else com.ks.streamflix.api.DiscoveryApi.PORT
        val pairing = host.pairing
        val server = normaliseServer(address, port, if (pairing != null) "https" else "http") ?: return _state.update { it.copy(error = "client.error.address") }
        val c = StreamflixClient(host.transport, server)
        work {
            requireLocalNetwork()
            pairing?.begin(server)
            val info = c.info()
            // A server from before pairing has no key to pin: it needs an update first.
            if (pairing != null && info.serverId.isEmpty()) throw ApiException(0, "client.error.oldServer")
            requireSameApi(info.apiVersion)
            // A DEV app never reads or changes a production server's data (specs/dev-variant.md).
            if (host.isDev && !info.dev) throw ApiException(0, "client.error.devOnly")
            if (info.setupNeeded) throw ApiException(0, "client.error.setupNeeded")
            client = c
            // While another server is in use, nothing is forgotten until this one is paired or signed in.
            if (kept == null) {
                settings.putString(SettingKeys.SERVER, server)
                settings.putString(SettingKeys.SERVER_ID, null)
                settings.putString(SettingKeys.TOKEN, null)
                forgetProfile()
            }
            _state.update { it.copy(server = server, serverName = info.name) }
            show(signInScreen())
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
        if (!pin.matches(Regex("\\d{4}"))) return _state.update { it.copy(error = "client.error.pin") }
        work {
            requireLocalNetwork()
            pairing.begin(c.server)
            val chosen = name.trim().take(64).ifEmpty { pairing.deviceName }
            val paired = pairing.pair(c, pin, chosen)
            c.token = paired.credential
            settings.putString(SettingKeys.DEVICE_NAME, chosen.takeIf { it != pairing.deviceName })
            leaveKept(c)
            settings.putString(SettingKeys.SERVER, c.server)
            settings.putString(SettingKeys.SERVER_ID, paired.serverId)
            settings.putString(SettingKeys.TOKEN, paired.credential)
            _state.update { it.copy(serverName = paired.serverName) }
            if (!askWho(c)) openHome()
        }
    }

    // ---- Pairing by QR code or link (phase 2, train B) --------------------------------------------

    /** Phones and desktop clients pair from a link; a TV, which cannot scan, keeps the PIN. */
    val pairsByLink: Boolean get() = trainB && host.pairing != null && !host.isTv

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
        _state.update { it.copy(user = null, rows = emptyList(), lastFocused = emptyMap()) }
    }

    fun signOut() {
        kept = null
        forgetOutside()
        val c = client
        viewModelScope.launch { c?.signOut() }
        settings.putString(SettingKeys.TOKEN, null)
        forgetProfile()
        _state.update { it.copy(user = null, rows = emptyList()) }
        show(signInScreen(), root = true)
    }

    // ---- Viewing profiles (phase 2, train B) --------------------------------------------------------

    /** Shows who may be watching, for a paired device on a server with profiles; false where there is nothing to ask. */
    private suspend fun askWho(c: StreamflixClient): Boolean {
        if (!trainB || !c.isDevice) return false
        val list = c.profiles() ?: return false
        _state.update { it.copy(profiles = list.profiles, device = list.device, pinFor = null, profile = null, rows = emptyList()) }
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
        if (profile.pin) _state.update { it.copy(pinFor = profile, error = null) } else watchAs(profile, null)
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
                _state.update { it.copy(lastFocused = it.lastFocused.filterKeys { key -> key == PROFILES_FOCUS }) }
            }
            settings.putString(SettingKeys.PROFILE, chosen.id.toString())
            _state.update { it.copy(profile = chosen.name, pinFor = null, rows = emptyList()) }
            openHome()
        }
    }

    /** The server ended the profile session (idle, a restart, or the administrator's change): choose again. */
    private fun profileEnded(c: StreamflixClient) {
        if (!trainB || client !== c || _state.value.screen == Screen.Profiles || _state.value.screen is Screen.PairLink) return
        job?.cancel()
        c.profileSession = null
        _state.update { it.copy(rows = emptyList(), pinFor = null, profile = null, busy = false) }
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

    /** Asks for this device's name again, for Settings; a server out of reach leaves the one shown. */
    fun refreshDeviceName() {
        val c = client ?: return
        if (_state.value.profile == null) return
        viewModelScope.launch {
            try {
                val name = c.profiles()?.device
                if (client === c) _state.update { it.copy(device = name) }
            } catch (_: ApiException) {
            }
        }
    }

    private fun forgetProfile() {
        settings.putString(SettingKeys.PROFILE, null)
        client?.profileSession = null
        _state.update { it.copy(profile = null, profiles = emptyList(), pinFor = null, device = null) }
    }

    /** Chooses another server. The one in use stays until the other is paired or signed in; Back returns to it. */
    fun changeServer() {
        val current = client
        if (current != null && kept == null) kept = Kept(current, _state.value.serverName, backStack.size)
        show(Screen.Connect)
        discover()
    }

    fun chooseLanguage(choice: LanguageChoice) {
        settings.putString(SettingKeys.LANGUAGE, choice.saved)
        _state.update { it.copy(language = choice) }
    }

    fun openSettings() = show(Screen.Settings)

    // ---- Browsing ---------------------------------------------------------------------------------

    private suspend fun openHome() {
        loadRows()
        show(Screen.Home, root = true)
        _state.update { it.copy(homeVersion = it.homeVersion + 1) }
        asked?.let(::openFromOutside)
    }

    /**
     * Opens the page of the item with [itemId], asked for from outside the app (the TV's Watch Next
     * row): at once on a screen of a signed-in app, else when the home screen is there.
     */
    fun openFromOutside(itemId: Long) {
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

    private fun forgetOutside() {
        asked = null
        plugins.signOutListeners.forEach { runCatching { it() } }
    }

    fun refreshHome() {
        work { loadRows(); _state.update { it.copy(homeVersion = it.homeVersion + 1) } }
    }

    private suspend fun loadRows() {
        val c = client ?: return
        // Home rows show what can be played now; a library page lists the rest, marked unavailable.
        val rows = c.libraries().map { library ->
            val (now, later) = c.items(library.id).partition { item -> item.available }
            LibraryRow(library, now, later.size)
        }
        _state.update { it.copy(rows = rows) }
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
        val c = client ?: return
        if (_state.value.busy) return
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
        _state.update { it.copy(resumeMs = null) }
        show(Screen.Detail(item))
        viewModelScope.launch { loadResume(c, item) }
        plugins.detailSections.forEach { section -> viewModelScope.launch { runCatching { section.load(c, item) } } }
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
        if ((_state.value.screen as? Screen.Detail)?.item?.id == item.id) _state.update { it.copy(resumeMs = resume?.takeIf { ms -> ms > 0 }) }
    }

    /** Plays [item] from [startMs]: in the app's own player, or in another player through a stream link. */
    fun play(item: Item, startMs: Long = 0) {
        val c = client ?: return
        unattended = 0
        heard = startMs to 0L
        if (host.hasPlayer) {
            work { show(Screen.Playing(item, playRequest(c, item, startMs))) }
        } else {
            work { if (!host.openExternally(c.streamLink(item.id))) throw ApiException(0, "client.error.noPlayer") }
        }
    }

    private suspend fun playRequest(c: StreamflixClient, item: Item, startMs: Long, convert: Boolean = false): PlayRequest {
        // A pinned player is never given a server it has no key for.
        val pins = if (host.pinnedPlayback) {
            setOf(settings.getString(SettingKeys.SERVER_ID) ?: throw ApiException(0, "client.error.unpaired"))
        } else emptySet()
        val url = if (host.playerSendsHeaders) c.streamUrl(item.id) else c.streamLink(item.id)
        var request = PlayRequest(url, c.authHeaders, item.title, startMs, serverPins = pins, convert = convert)
        // A decorator may refuse with a reason the user should see (the server is busy, no FFmpeg).
        plugins.playDecorators.forEach { d -> request = d(c, item, request) }
        return request
    }

    /**
     * The player could not play [item]. A format this device cannot play is asked for once more,
     * converted by the server, from [positionMs]; true when that is being done.
     */
    fun playbackFailed(item: Item, positionMs: Long, problem: PlaybackProblem): Boolean {
        val c = client ?: return false
        val playing = _state.value.screen as? Screen.Playing ?: return false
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

    /** The screens behind the player follow it from [from] to [to]: its page, and the D-pad's focus. */
    private fun movedOn(c: StreamflixClient, from: Item, to: Item) {
        _state.update { s -> s.copy(lastFocused = s.lastFocused.mapValues { if (it.value == from.id) to.id else it.value }) }
        if ((backStack.lastOrNull() as? Screen.Detail)?.item?.id != from.id) return
        backStack[backStack.lastIndex] = Screen.Detail(to)
        _state.update { it.copy(resumeMs = null) }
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
        forgetOutside()
        forgetProfile()
        settings.putString(SettingKeys.TOKEN, null)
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
        viewModelScope.launch {
            plugins.playbackListeners.forEach { runCatching { it.stopped(c, item, positionMs, durationMs) } }
            loadResume(c, item)
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /** Runs [block] with the busy flag; a failure becomes the error shown on the current screen. */
    private fun work(block: suspend () -> Unit): Job {
        job?.cancel()
        _state.update { it.copy(busy = true, error = null) }
        return viewModelScope.launch {
            try {
                block()
            } catch (e: ApiException) {
                var code = e.code
                if (e.status == 401 && _state.value.screen != signInScreen() && client?.token != null) {
                    // Revoked on the server, or its user removed: pair again (or sign in, on the desktop).
                    settings.putString(SettingKeys.TOKEN, null)
                    forgetOutside()
                    forgetProfile()
                    show(signInScreen(), root = true)
                    if (host.pairing != null) code = "client.error.unpaired"
                }
                val c = client
                if (trainB && c != null && code == ProfilesApi.SELECT_ERROR) profileEnded(c) else _state.update { it.copy(error = code) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }.also { job = it }
    }
}
