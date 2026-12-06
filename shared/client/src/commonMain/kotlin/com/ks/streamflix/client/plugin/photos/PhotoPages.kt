package com.ks.streamflix.client.plugin.photos

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoFolder
import com.ks.streamflix.api.PhotoMonth
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.plugin.PluginPage
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_photos_count
import com.ks.streamflix.client.resources.client_photos_no_albums
import com.ks.streamflix.client.resources.client_photos_no_folders
import com.ks.streamflix.client.resources.client_photos_tab_albums
import com.ks.streamflix.client.resources.client_photos_tab_folders
import com.ks.streamflix.client.resources.client_photos_tab_timeline
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.BackRow
import com.ks.streamflix.client.ui.CardShape
import com.ks.streamflix.client.ui.ChoiceButton
import com.ks.streamflix.client.ui.ErrorText
import com.ks.streamflix.client.ui.Muted
import com.ks.streamflix.client.ui.UiState
import com.ks.streamflix.client.ui.focusRing
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

enum class PhotoTab { Timeline, Folders, Albums }

/** One folder's or album's photos. */
class PhotoCollectionPage(val title: String, val photos: PhotoList) : PluginPage {
    val grid = GridMemory()

    override fun onOpen(vm: AppViewModel) { photos.more(vm) }

    fun open(vm: AppViewModel, index: Int) = vm.openPage(PhotoViewerPage(photos, index, grid))

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BackRow(vm, title)
            // A video that could not be played.
            ErrorText(state.error)
            PhotoGrid(vm, photos, grid, open = { open(vm, it) })
        }
    }
}

/**
 * A photo library: the timeline by date taken with a list of months to jump to, the folders, and
 * the albums made on the server.
 */
class PhotoLibraryPage(val library: Library, private val pageSize: Int) : PluginPage {
    var tab by mutableStateOf(PhotoTab.Timeline)
        private set
    var timeline by mutableStateOf(timelineFrom(null))
        private set
    var months by mutableStateOf<List<PhotoMonth>>(emptyList())
        private set
    /** The month last jumped to. */
    var month by mutableStateOf<String?>(null)
        private set
    /** Null until loaded. */
    var folders by mutableStateOf<List<PhotoFolder>?>(null)
        private set
    var albums by mutableStateOf<List<PhotoAlbum>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var grid by mutableStateOf(GridMemory())
        private set
    private val cards = LazyGridState()
    /** The folder or album last opened, to focus on return (D-pad). */
    private var card: String? = null
    private var restoreCard = false

    private fun timelineFrom(cursor: String?) = PhotoList(cursor) { client, next -> client.photoTimeline(library.id, next, pageSize) }

    /** A server from before the timeline API answers 404: the app's plain grid takes this page's place. */
    private fun withoutTimeline(vm: AppViewModel): (ApiException) -> Boolean = { e ->
        (e.status == 404).also { if (it) vm.showPlainLibrary(this, library) }
    }

    override fun onOpen(vm: AppViewModel) {
        timeline.more(vm, withoutTimeline(vm))
        load(vm) { months = it.photoMonths(library.id) }
    }

    /** New photos show when the app comes back, unless that would move someone away from older ones. */
    override fun onForeground(vm: AppViewModel) {
        load(vm) { months = it.photoMonths(library.id) }
        when (tab) {
            PhotoTab.Timeline -> if (month == null && grid.scroll.firstVisibleItemIndex == 0) {
                timeline = timelineFrom(null)
                grid.target = GridMemory.FIRST
                timeline.more(vm, withoutTimeline(vm))
            }
            PhotoTab.Folders -> load(vm) { folders = it.photoFolders(library.id) }
            PhotoTab.Albums -> load(vm) { albums = it.photoAlbums() }
        }
    }

    private fun load(vm: AppViewModel, block: suspend (StreamflixClient) -> Unit) {
        val client = vm.client ?: return
        vm.viewModelScope.launch {
            try {
                block(client)
                error = null
            } catch (e: ApiException) {
                // A missing API is handled by the timeline.
                if (e.status != 404) { error = e.code; vm.pageFailed(e, client) }
            }
        }
    }

    fun choose(vm: AppViewModel, next: PhotoTab) {
        tab = next
        error = null
        restoreCard = false
        when (next) {
            PhotoTab.Timeline -> Unit
            PhotoTab.Folders -> load(vm) { folders = it.photoFolders(library.id) }
            PhotoTab.Albums -> load(vm) { albums = it.photoAlbums() }
        }
    }

    /**
     * Shows [to] (`YYYY-MM`): scrolls there when it is loaded, else loads the timeline from that
     * month on. The newest month brings back the timeline from its start.
     */
    fun jump(vm: AppViewModel, to: String) {
        val newest = to == months.firstOrNull()?.month
        val loaded = timeline.entries.firstOrNull { it.takenAt.startsWith(to) }
        // The newest month is only "loaded" when the list starts at the top.
        if (loaded != null && (!newest || month == null)) {
            grid.target = loaded.item.id
        } else {
            timeline = timelineFrom(if (newest) null else PhotosApi.monthCursor(to))
            grid = GridMemory()
            timeline.more(vm, withoutTimeline(vm))
        }
        month = if (newest) null else to
    }

    fun open(vm: AppViewModel, index: Int) = vm.openPage(PhotoViewerPage(timeline, index, grid))

    fun openFolder(vm: AppViewModel, folder: PhotoFolder) {
        card = "folder-${folder.folder}"
        restoreCard = true
        vm.openPage(PhotoCollectionPage(folder.name, PhotoList { client, next -> client.folderPhotos(folder.libraryId, folder.folder, next, pageSize) }))
    }

    fun openAlbum(vm: AppViewModel, album: PhotoAlbum) {
        card = "album-${album.id}"
        restoreCard = true
        vm.openPage(PhotoCollectionPage(album.name, PhotoList { client, next -> client.albumPhotos(album.id, next, pageSize) }))
    }

    @Composable
    override fun Content(vm: AppViewModel, state: UiState) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BackRow(vm, com.ks.streamflix.client.ui.libraryTitle(library))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((one, label) in listOf(
                    PhotoTab.Timeline to Res.string.client_photos_tab_timeline,
                    PhotoTab.Folders to Res.string.client_photos_tab_folders,
                    PhotoTab.Albums to Res.string.client_photos_tab_albums,
                )) ChoiceButton(stringResource(label), tab == one) { choose(vm, one) }
            }
            ErrorText(error ?: state.error)
            when (tab) {
                PhotoTab.Timeline -> {
                    if (months.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(2.dp)) {
                        items(months, key = { it.month }) { one ->
                            ChoiceButton(monthName(one.month), month == one.month) { jump(vm, one.month) }
                        }
                    }
                    PhotoGrid(vm, timeline, grid, open = { open(vm, it) }, refused = withoutTimeline(vm))
                }
                PhotoTab.Folders -> Cards(
                    vm, folders?.map { Card("folder-${it.folder}", it.name, it.count, it.coverItemId) { openFolder(vm, it) } },
                    stringResource(Res.string.client_photos_no_folders),
                )
                PhotoTab.Albums -> Cards(
                    vm, albums?.map { Card("album-${it.id}", it.name, it.count, it.coverItemId) { openAlbum(vm, it) } },
                    stringResource(Res.string.client_photos_no_albums),
                )
            }
        }
    }

    private class Card(val key: String, val name: String, val count: Int, val cover: Long?, val open: () -> Unit)

    @Composable
    private fun Cards(vm: AppViewModel, shown: List<Card>?, empty: String) {
        if (shown == null) {
            if (error == null) CircularProgressIndicator()
            return
        }
        if (shown.isEmpty()) Muted(empty)
        val widthPx = with(LocalDensity.current) { CARD.roundToPx() }
        LazyVerticalGrid(
            GridCells.Adaptive(CARD), state = cards, contentPadding = PaddingValues(2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shown, key = { it.key }) { one ->
                val focus = remember { FocusRequester() }
                Column(
                    Modifier.focusRequester(focus).focusRing(CardShape).border(1.dp, MaterialTheme.colorScheme.outline, CardShape)
                        .clip(CardShape).clickable(onClick = one.open).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Thumbnail(vm, one.cover, widthPx, one.name, Modifier.aspectRatio(1f).clip(CardShape))
                    Text(one.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Muted(pluralStringResource(Res.plurals.client_photos_count, one.count, one.count.toString()))
                }
                if (restoreCard && card == one.key) LaunchedEffect(Unit) {
                    if (vm.host.isTv) runCatching { focus.requestFocus() }
                    restoreCard = false
                }
            }
        }
    }
}

private val CARD = 150.dp
