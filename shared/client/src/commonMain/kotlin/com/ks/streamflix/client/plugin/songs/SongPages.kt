package com.ks.streamflix.client.plugin.songs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.SongEntry
import com.ks.streamflix.client.SongInfo
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.plugin.PluginPage
import com.ks.streamflix.client.plugin.photos.Thumbnail
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_songs_add
import com.ks.streamflix.client.resources.client_songs_confirm_delete
import com.ks.streamflix.client.resources.client_songs_count
import com.ks.streamflix.client.resources.client_songs_create
import com.ks.streamflix.client.resources.client_songs_delete
import com.ks.streamflix.client.resources.client_songs_empty
import com.ks.streamflix.client.resources.client_songs_more
import com.ks.streamflix.client.resources.client_songs_new_playlist
import com.ks.streamflix.client.resources.client_songs_no_playlists
import com.ks.streamflix.client.resources.client_songs_play_all
import com.ks.streamflix.client.resources.client_songs_shuffle
import com.ks.streamflix.client.resources.client_songs_stopped_at
import com.ks.streamflix.client.resources.client_songs_tab_albums
import com.ks.streamflix.client.resources.client_songs_tab_artists
import com.ks.streamflix.client.resources.client_songs_tab_folders
import com.ks.streamflix.client.resources.client_songs_tab_playlists
import com.ks.streamflix.client.resources.client_songs_tab_songs
import com.ks.streamflix.client.resources.common_cancel
import com.ks.streamflix.client.resources.common_remove
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.BackRow
import com.ks.streamflix.client.ui.CardShape
import com.ks.streamflix.client.ui.ChoiceButton
import com.ks.streamflix.client.ui.ErrorText
import com.ks.streamflix.client.ui.ListRow
import com.ks.streamflix.client.ui.Muted
import com.ks.streamflix.client.ui.PillShape
import com.ks.streamflix.client.ui.UiState
import com.ks.streamflix.client.ui.focusRing
import com.ks.streamflix.client.ui.formatTime
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

enum class SongTab { Albums, Artists, Songs, Folders, Playlists }

/** One line of a list that opens something: an album, an artist, a folder or a playlist. */
class SongGroup(val key: String, val name: String, val detail: String?, val count: Int, val cover: Long?, val open: (AppViewModel) -> Unit)

/** A page that asks the server for what it shows, and says when that fails. */
abstract class SongsPageBase : PluginPage {
    var error by mutableStateOf<String?>(null)
        protected set
    val list = LazyListState()
    /** The row last opened, to focus on return (D-pad). */
    var opened: String? = null
    var restore = false

    /** [missing] is told when the server answers "not found": it has no songs API, or what was shown is gone. */
    fun load(vm: AppViewModel, missing: (() -> Unit)? = null, block: suspend (StreamflixClient) -> Unit) {
        val client = vm.client ?: return
        vm.viewModelScope.launch {
            try {
                block(client)
                error = null
            } catch (e: ApiException) {
                if (e.status == 404 && missing != null) {
                    missing()
                } else {
                    error = e.code
                    vm.pageFailed(e, client)
                }
            }
        }
    }

    fun leaveFor(key: String) {
        opened = key
        restore = true
    }

    /** [requester] takes the remote's focus when the screen returns to the row [key]. */
    @Composable
    fun Restore(vm: AppViewModel, key: String, requester: FocusRequester) {
        if (restore && opened == key) LaunchedEffect(Unit) {
            if (vm.host.isTv) runCatching { requester.requestFocus() }
            restore = false
        }
    }

    @Composable
    fun Groups(vm: AppViewModel, groups: List<SongGroup>?, empty: String) {
        if (groups == null) {
            if (error == null) CircularProgressIndicator()
            return
        }
        if (groups.isEmpty()) Muted(empty)
        val widthPx = with(LocalDensity.current) { COVER.roundToPx() }
        LazyColumn(state = list, contentPadding = PaddingValues(2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(groups, key = { _, one -> one.key }) { _, one ->
                val focus = remember { FocusRequester() }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Thumbnail(vm, one.cover, widthPx, one.name, Modifier.widthIn(max = COVER).size(COVER).clip(CardShape))
                    val count = pluralStringResource(Res.plurals.client_songs_count, one.count, one.count.toString())
                    ListRow(one.name, listOfNotNull(one.detail, count).joinToString(" · "), Modifier.focusRequester(focus)) {
                        leaveFor(one.key)
                        one.open(vm)
                    }
                }
                Restore(vm, one.key, focus)
            }
        }
    }
}

/** A songs library: its albums, artists, songs, folders, and the user's playlists. */
class SongsLibraryPage(val library: Library) : SongsPageBase() {
    var tab by mutableStateOf(SongTab.Albums)
        private set
    /** Null until loaded. */
    var groups by mutableStateOf<List<SongGroup>?>(null)
        private set
    /** The "Songs" tab: every song, a page at a time. */
    val all = SongList { client, offset -> client.songs(library.id, offset = offset).let { it.songs to it.nextOffset } }
    private var name by mutableStateOf("")

    override fun onOpen(vm: AppViewModel) = choose(vm, tab)

    override fun onForeground(vm: AppViewModel) = reload(vm)

    fun choose(vm: AppViewModel, next: SongTab) {
        if (next != tab) {
            tab = next
            groups = null
            restore = false
        }
        error = null
        reload(vm)
    }

    private fun reload(vm: AppViewModel) {
        val chosen = tab
        // A server from before songs libraries has no such API: the app's plain grid takes the page's place.
        val plain = { vm.showPlainLibrary(this, library) }
        // An answer for a tab no longer shown is dropped.
        fun show(found: List<SongGroup>) { if (tab == chosen) groups = found }
        when (chosen) {
            SongTab.Albums -> load(vm, plain) { c ->
                show(c.songAlbums(library.id).map { a ->
                    SongGroup("album-${a.id}", a.title, a.artist, a.count, a.coverItemId) { vm ->
                        vm.openPage(SongListPage(a.title, album = true) { client, _ -> client.albumSongs(a.id) to null })
                    }
                })
            }
            SongTab.Artists -> load(vm, plain) { c ->
                show(c.songArtists(library.id).map { a ->
                    SongGroup("artist-${a.name}", a.name, null, a.songs, a.coverItemId) { vm ->
                        vm.openPage(SongListPage(a.name) { client, offset -> client.songs(library.id, artist = a.name, offset = offset).let { it.songs to it.nextOffset } })
                    }
                })
            }
            SongTab.Songs -> all.reload(vm, this)
            SongTab.Folders -> load(vm, plain) { c ->
                show(c.songFolders(library.id).map { f ->
                    SongGroup("folder-${f.folder}", f.name, null, f.count, f.coverItemId) { vm ->
                        vm.openPage(SongListPage(f.name) { client, offset ->
                            client.songs(f.libraryId, folder = f.folder, offset = offset).let { it.songs to it.nextOffset }
                        })
                    }
                })
            }
            SongTab.Playlists -> load(vm, plain) { c ->
                show(c.playlists().map { p ->
                    SongGroup("playlist-${p.id}", p.name, null, p.count, p.coverItemId) { vm ->
                        vm.openPage(SongListPage(p.name, playlist = p.id) { client, _ -> client.playlistSongs(p.id).songs to null })
                    }
                })
            }
        }
    }

    fun create(vm: AppViewModel) {
        val wanted = name.trim()
        if (wanted.isEmpty()) return
        load(vm) { c ->
            c.createPlaylist(wanted)
            name = ""
            reload(vm)
        }
    }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BackRow(vm, com.ks.streamflix.client.ui.libraryTitle(library))
            // The remote starts on the chosen tab; on return it goes to the row last opened.
            val chosen = remember { FocusRequester() }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((one, label) in listOf(
                    SongTab.Albums to Res.string.client_songs_tab_albums,
                    SongTab.Artists to Res.string.client_songs_tab_artists,
                    SongTab.Songs to Res.string.client_songs_tab_songs,
                    SongTab.Folders to Res.string.client_songs_tab_folders,
                    SongTab.Playlists to Res.string.client_songs_tab_playlists,
                )) ChoiceButton(stringResource(label), tab == one, if (tab == one) Modifier.focusRequester(chosen) else Modifier) { choose(vm, one) }
            }
            LaunchedEffect(Unit) { if (vm.host.isTv && !restore) runCatching { chosen.requestFocus() } }
            ErrorText(error ?: state.error)
            when (tab) {
                SongTab.Songs -> all.Content(vm, this@SongsLibraryPage)
                SongTab.Playlists -> {
                    NameField(name, { name = it }) { create(vm) }
                    Groups(vm, groups, stringResource(Res.string.client_songs_no_playlists))
                }
                else -> Groups(vm, groups, stringResource(Res.string.client_songs_empty))
            }
        }
    }
}

/** A playlist's name, with the button that makes it. */
@Composable
private fun NameField(name: String, change: (String) -> Unit, create: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            name, { change(it.take(100)) }, singleLine = true, label = { Text(stringResource(Res.string.client_songs_new_playlist)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { create() }),
        )
        OutlinedButton(onClick = create, modifier = Modifier.focusRing(PillShape)) { Text(stringResource(Res.string.client_songs_create)) }
    }
}

/** Songs in the order they play, loaded a page at a time by [fetch] (the songs, and where the next page starts). */
class SongList(private val fetch: suspend (StreamflixClient, Int) -> Pair<List<SongEntry>, Int?>) {
    /** Null until loaded. */
    var songs by mutableStateOf<List<SongEntry>?>(null)
        private set
    var nextOffset by mutableStateOf<Int?>(null)
        private set

    /** Where each song was stopped (item id to position), from the server's watch state; empty without it. */
    var stopped by mutableStateOf<Map<Long, Long>>(emptyMap())
        private set

    private suspend fun loadStopped(client: StreamflixClient, found: List<SongEntry>) {
        stopped = runCatching {
            found.map { it.item.libraryId }.distinct().flatMap { client.progress(it) }
                // A song heard to its end starts again from the top.
                .filter { !it.watched && it.positionMs >= STOPPED_MIN_MS }.associate { it.itemId to it.positionMs }
        }.getOrDefault(emptyMap())
    }

    fun reload(vm: AppViewModel, page: SongsPageBase, missing: (() -> Unit)? = null) = page.load(vm, missing) { client ->
        // As many as were shown, so the row to return to is there again.
        val shown = songs?.size ?: 0
        var (found, next) = fetch(client, 0)
        while (next != null && found.size < shown) {
            val more = fetch(client, next!!)
            found = found + more.first
            next = more.second
        }
        songs = found
        nextOffset = next
        loadStopped(client, found)
    }

    fun more(vm: AppViewModel, page: SongsPageBase) {
        val from = nextOffset ?: return
        // One request at a time.
        nextOffset = null
        page.load(vm) { client ->
            val (found, next) = try {
                fetch(client, from)
            } catch (e: ApiException) {
                nextOffset = from
                throw e
            }
            songs = songs.orEmpty() + found
            nextOffset = next
            loadStopped(client, songs.orEmpty())
        }
    }

    /** What the player is given: each song under the title its tags say. */
    fun queue() = songs.orEmpty().map { it.item.copy(title = it.title) }.filter { it.available }

    fun play(vm: AppViewModel, itemId: Long? = null, shuffled: Boolean = false) {
        val queue = queue().let { if (shuffled) it.shuffled() else it }
        val first = if (itemId == null) queue.firstOrNull() else queue.firstOrNull { it.id == itemId }
        val info = songs.orEmpty().associate { it.item.id to SongInfo(it.artist, it.album) }
        if (first != null) vm.playQueue(first, queue, info)
    }

    /**
     * The list; [numbered] shows track numbers (an album); [playlist] adds a button that takes a
     * song out of that playlist, else one that adds it to one.
     */
    @Composable
    fun Content(vm: AppViewModel, page: SongsPageBase, playlist: Long? = null, numbered: Boolean = false) {
        val shown = songs
        if (shown == null) {
            if (page.error == null) CircularProgressIndicator()
            return
        }
        if (shown.isEmpty()) Muted(stringResource(Res.string.client_songs_empty))
        LazyColumn(state = page.list, contentPadding = PaddingValues(2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(shown, key = { _, one -> one.item.id }) { _, one ->
                val key = "song-${one.item.id}"
                val focus = remember { FocusRequester() }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val number = one.track?.takeIf { numbered }?.let { "$it. " }.orEmpty()
                    val add = stringResource(Res.string.client_songs_add)
                    val at = stopped[one.item.id]?.let { stringResource(Res.string.client_songs_stopped_at, formatTime(it)) }
                    val detail = listOfNotNull(one.artist, one.durationMs?.let(::formatTime), at).joinToString(" · ")
                    ListRow(number + one.title, detail.ifEmpty { null }, Modifier.weight(1f).focusRequester(focus)) {
                        page.leaveFor(key)
                        play(vm, one.item.id)
                    }
                    OutlinedButton(
                        onClick = {
                            if (playlist == null) {
                                page.leaveFor(key)
                                vm.openPage(AddToPlaylistPage(one.item.id, one.title))
                            } else {
                                page.load(vm) { client ->
                                    client.removeFromPlaylist(playlist, one.item.id)
                                    reload(vm, page)
                                }
                            }
                        },
                        // "+" is read out as what it does.
                        modifier = Modifier.focusRing(PillShape).then(if (playlist == null) Modifier.semantics { contentDescription = add } else Modifier),
                    ) { Text(if (playlist == null) "+" else stringResource(Res.string.common_remove)) }
                }
                page.Restore(vm, key, focus)
            }
            if (nextOffset != null) item(key = "more") {
                OutlinedButton(onClick = { more(vm, page) }, modifier = Modifier.focusRing(PillShape)) {
                    Text(stringResource(Res.string.client_songs_more))
                }
            }
        }
    }
}

/** An album's, artist's, folder's or playlist's songs. */
class SongListPage(
    val title: String,
    val playlist: Long? = null,
    /** An album: its songs show their track numbers. */
    val album: Boolean = false,
    fetch: suspend (StreamflixClient, Int) -> Pair<List<SongEntry>, Int?>,
) : SongsPageBase() {
    val songs = SongList(fetch)
    private var deleting by mutableStateOf(false)

    override fun onOpen(vm: AppViewModel) { songs.reload(vm, this) }

    override fun onForeground(vm: AppViewModel) { songs.reload(vm, this) }

    override fun onBack(): Boolean = deleting.also { deleting = false }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BackRow(vm, title)
            val first = remember { FocusRequester() }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { songs.play(vm) }, modifier = Modifier.focusRequester(first).focusRing(PillShape)) {
                    Text(stringResource(Res.string.client_songs_play_all))
                }
                OutlinedButton(onClick = { songs.play(vm, shuffled = true) }, modifier = Modifier.focusRing(PillShape)) {
                    Text(stringResource(Res.string.client_songs_shuffle))
                }
                if (playlist != null) {
                    if (deleting) {
                        Muted(stringResource(Res.string.client_songs_confirm_delete))
                        OutlinedButton(
                            onClick = { load(vm) { it.deletePlaylist(playlist); vm.back(); vm.back() } },
                            modifier = Modifier.focusRing(PillShape),
                        ) { Text(stringResource(Res.string.client_songs_delete)) }
                        OutlinedButton(onClick = { deleting = false }, modifier = Modifier.focusRing(PillShape)) {
                            Text(stringResource(Res.string.common_cancel))
                        }
                    } else {
                        OutlinedButton(onClick = { deleting = true }, modifier = Modifier.focusRing(PillShape)) {
                            Text(stringResource(Res.string.client_songs_delete))
                        }
                    }
                }
            }
            LaunchedEffect(Unit) { if (vm.host.isTv && !restore) runCatching { first.requestFocus() } }
            ErrorText(error ?: state.error)
            songs.Content(vm, this@SongListPage, playlist, album)
        }
    }
}

/** Puts one song into one of the user's playlists, or into a new one. */
class AddToPlaylistPage(private val itemId: Long, private val song: String) : SongsPageBase() {
    private var groups by mutableStateOf<List<SongGroup>?>(null)
    private var name by mutableStateOf("")

    override fun onOpen(vm: AppViewModel) = load(vm) { c ->
        groups = c.playlists().map { p -> SongGroup("playlist-${p.id}", p.name, null, p.count, p.coverItemId) { add(it, p.id) } }
    }

    fun add(vm: AppViewModel, playlist: Long) = load(vm) {
        it.addToPlaylist(playlist, itemId)
        vm.back()
    }

    private fun create(vm: AppViewModel) {
        val wanted = name.trim()
        if (wanted.isEmpty()) return
        load(vm) { c -> add(vm, c.createPlaylist(wanted).id) }
    }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BackRow(vm, stringResource(Res.string.client_songs_add))
            Muted(song)
            NameField(name, { name = it }) { create(vm) }
            ErrorText(error ?: state.error)
            Groups(vm, groups, stringResource(Res.string.client_songs_no_playlists))
        }
    }
}

private val COVER = 56.dp

/** Less than this is the start of a song, not a place to go on from. */
private const val STOPPED_MIN_MS = 5_000L
