package com.ks.streamflix.client.plugin

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import com.ks.streamflix.client.PlayRequest
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.Library
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.UiState
import com.ks.streamflix.client.PlatformHost
import com.ks.streamflix.client.net.StreamflixClient

/**
 * A feature outside the apps' core (sign-in, browsing, playing). Each entry point passes the
 * plugins it includes; the core never knows which exist (specs/media-server-plan.md).
 */
interface ClientPlugin {
    val id: String
    fun install(context: ClientPluginContext)
}

/** A row on the home screen above the libraries. [refresh] is called whenever the home screen opens. */
interface HomeSection {
    suspend fun refresh(client: StreamflixClient)

    /** The items this section shows, in order (the home screen's first D-pad focus goes to the first card on screen). */
    val items: List<Item> get() = emptyList()

    /**
     * The section's rows. [focusId] is the card that should take the D-pad focus (null: none), and
     * [onFocused] is called when one of its cards gets the focus; pass both to [com.ks.streamflix.client.ui.ItemRow].
     */
    @Composable
    fun Content(open: (Item) -> Unit, focusId: Long?, onFocused: () -> Unit)
}

/** A button on an item's page, after Play. */
class ItemAction(
    val id: String,
    val label: @Composable () -> String,
    val isAvailable: () -> Boolean = { true },
    val run: suspend (client: StreamflixClient, item: Item) -> Unit,
)

/** Whether the viewer has watched an item, for the "Watched" box on its page. */
interface WatchedState {
    /** Null when the server keeps no such thing. */
    suspend fun isWatched(client: StreamflixClient, item: Item): Boolean?

    suspend fun set(client: StreamflixClient, item: Item, watched: Boolean)
}

/** A part of an item's page under its title (details, tracks, a subtitle choice). [load] runs when the page opens. */
interface DetailSection {
    suspend fun load(client: StreamflixClient, item: Item)

    @Composable
    fun Content(item: Item)
}

/** Hears what the built-in player does. */
interface PlaybackListener {
    /** The player moved on to [item], the next episode. */
    suspend fun started(client: StreamflixClient, item: Item) {}
    suspend fun progress(client: StreamflixClient, item: Item, positionMs: Long, durationMs: Long) {}
    suspend fun stopped(client: StreamflixClient, item: Item, positionMs: Long, durationMs: Long) {}
}

/**
 * A screen a plugin brings, on the app's back stack. The object lives as long as it is on the stack,
 * so what it loaded and where it was scrolled are still there on return.
 */
interface PluginPage {
    /** True for a page on the whole screen, without the app's margins. */
    val fullScreen: Boolean get() = false

    /** Called once, when the page is opened: start loading here. */
    fun onOpen(vm: AppViewModel) {}

    /** The app came back to the front with this page on screen. */
    fun onForeground(vm: AppViewModel) {}

    /** Back was pressed: true when the page used it itself (to close something it shows). */
    fun onBack(): Boolean = false

    @Composable
    fun Content(vm: AppViewModel, state: UiState)
}

/** Hears what happens to the saved servers (several servers, phase 2 train B). */
interface ServerListener {
    /** Another server is shown from now on: forget what is held in memory about the one before. */
    fun switched() {}

    /** What was handed outside the app without naming a server (before there were several) is [server]'s. */
    fun adopted(server: String) {}
}

class ClientPluginContext internal constructor(val host: PlatformHost) {
    internal val homeSections = mutableListOf<HomeSection>()
    internal val itemActions = mutableListOf<ItemAction>()
    internal var watched: WatchedState? = null
    internal var searchPage: (() -> PluginPage)? = null
    internal val playbackListeners = mutableListOf<PlaybackListener>()
    internal val resumeProviders = mutableListOf<suspend (StreamflixClient, Item) -> Long?>()
    internal val cardImages = mutableListOf<suspend (StreamflixClient, Item, Int) -> ImageBitmap?>()
    internal val cardBackdrops = mutableListOf<suspend (StreamflixClient, Item, Int) -> ImageBitmap?>()
    internal val detailSections = mutableListOf<DetailSection>()
    internal val playDecorators = mutableListOf<suspend (StreamflixClient, Item, PlayRequest) -> PlayRequest>()
    internal val settingsSections = mutableListOf<@Composable () -> Unit>()
    internal val playbackSettings = mutableListOf<@Composable () -> Unit>()
    internal val libraryPages = mutableListOf<(Library) -> PluginPage?>()
    internal val itemPages = mutableListOf<(Item, List<Item>) -> PluginPage?>()

    internal val signOutListeners = mutableListOf<(String?) -> Unit>()
    internal val serverListeners = mutableListOf<ServerListener>()
    internal val foregroundListeners = mutableListOf<() -> Unit>()
    internal val closeListeners = mutableListOf<() -> Unit>()

    fun addHomeSection(section: HomeSection) { homeSections += section }
    fun addItemAction(action: ItemAction) { itemActions += action }
    fun setWatchedState(state: WatchedState) { watched = state }
    /** The page the home screen’s Search button opens. */
    fun setSearchPage(page: () -> PluginPage) { searchPage = page }

    fun addPlaybackListener(listener: PlaybackListener) { playbackListeners += listener }

    /**
     * The app no longer uses what it did on a server (signed out, revoked, removed, another viewer,
     * or without several servers another one chosen): forget what was handed outside the app. The
     * argument is the saved server it is about, or null for everything (without several servers).
     */
    fun addSignOutListener(listener: (server: String?) -> Unit) { signOutListeners += listener }

    fun addServerListener(listener: ServerListener) { serverListeners += listener }

    /** Where to start an item (ms), for "Resume"; the first non-null answer wins. */
    fun addResumePosition(provider: suspend (StreamflixClient, Item) -> Long?) { resumeProviders += provider }

    /** The picture on an item's card, [width] pixels wide; the first non-null answer wins. */
    fun addCardImage(provider: suspend (client: StreamflixClient, item: Item, width: Int) -> ImageBitmap?) { cardImages += provider }

    /** The landscape still/backdrop on an episode card, [width] pixels wide; the first non-null answer wins. */
    fun addCardBackdrop(provider: suspend (client: StreamflixClient, item: Item, width: Int) -> ImageBitmap?) { cardBackdrops += provider }

    fun addDetailSection(section: DetailSection) { detailSections += section }

    internal var showsVersion = false

    /** A Settings section names the app's version, so the screen does not name it again. */
    fun showsVersion() { showsVersion = true }

    /** A section of the Settings screen (app updates, for example). */
    fun addSettingsSection(content: @Composable () -> Unit) { settingsSections += content }

    /** Rows in Settings' Playback section (specs/settings-page.md), each a label and its drop-down. */
    fun addPlaybackSetting(content: @Composable () -> Unit) { playbackSettings += content }

    /** A page of the plugin's own for a library, instead of the core's grid; the first non-null answer wins. */
    fun addLibraryPage(provider: (Library) -> PluginPage?) { libraryPages += provider }

    /** A page of the plugin's own for an item, shown among the items listed with it; the first non-null answer wins. */
    fun addItemPage(provider: (item: Item, among: List<Item>) -> PluginPage?) { itemPages += provider }

    /** Changes what the built-in player is asked to play (for example adds the chosen subtitles). */
    fun addPlayDecorator(decorator: suspend (StreamflixClient, Item, PlayRequest) -> PlayRequest) { playDecorators += decorator }

    /** Invoked when the app comes back to the foreground (`SF-099`). */
    fun addForegroundListener(listener: () -> Unit) { foregroundListeners += listener }

    /** Invoked when the owning [AppViewModel] is cleared (`SF-099`). */
    fun addCloseListener(listener: () -> Unit) { closeListeners += listener }
}

/** What the installed plugins added, for the core's screens. */
class InstalledPlugins(
    val homeSections: List<HomeSection>,
    val itemActions: List<ItemAction>,
    val watched: WatchedState?,
    val playbackListeners: List<PlaybackListener>,
    val resumeProviders: List<suspend (StreamflixClient, Item) -> Long?>,
    val cardImages: List<suspend (StreamflixClient, Item, Int) -> ImageBitmap?> = emptyList(),
    val detailSections: List<DetailSection> = emptyList(),
    val playDecorators: List<suspend (StreamflixClient, Item, PlayRequest) -> PlayRequest> = emptyList(),
    val settingsSections: List<@Composable () -> Unit> = emptyList(),
    val libraryPages: List<(Library) -> PluginPage?> = emptyList(),
    val itemPages: List<(Item, List<Item>) -> PluginPage?> = emptyList(),
    val signOutListeners: List<(String?) -> Unit> = emptyList(),
    val serverListeners: List<ServerListener> = emptyList(),
    val searchPage: (() -> PluginPage)? = null,
    val showsVersion: Boolean = false,
    val cardBackdrops: List<suspend (StreamflixClient, Item, Int) -> ImageBitmap?> = emptyList(),
    val playbackSettings: List<@Composable () -> Unit> = emptyList(),
    val foregroundListeners: List<() -> Unit> = emptyList(),
    val closeListeners: List<() -> Unit> = emptyList(),
) {
    companion object {
        fun install(plugins: List<ClientPlugin>, host: PlatformHost): InstalledPlugins {
            val ids = plugins.map { it.id }
            require(ids.size == ids.toSet().size) { "Two plugins have the same id: $ids" }
            val context = ClientPluginContext(host)
            plugins.forEach { it.install(context) }
            return InstalledPlugins(
                context.homeSections, context.itemActions, context.watched, context.playbackListeners, context.resumeProviders,
                context.cardImages, context.detailSections, context.playDecorators, context.settingsSections,
                context.libraryPages, context.itemPages, context.signOutListeners, context.serverListeners,
                context.searchPage, context.showsVersion, context.cardBackdrops, context.playbackSettings,
                context.foregroundListeners, context.closeListeners,
            )
        }
    }
}
