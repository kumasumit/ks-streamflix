package com.ks.streamflix.client.plugin.photos

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.ui.AppViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Photos in the server's order (newest first), loaded a page at a time. The grid and the viewer
 * share one list, so stepping in the viewer loads the pages the grid then has too. It holds the
 * photos' facts only, never their pictures.
 */
class PhotoList(
    startCursor: String? = null,
    private val fetch: suspend (client: StreamflixClient, cursor: String?) -> PhotoPage,
) {
    var entries by mutableStateOf<List<PhotoEntry>>(emptyList())
        private set
    /** True when the last page is in. */
    var done by mutableStateOf(false)
        private set
    /** A language-file key, when the last page asked for did not come. */
    var error by mutableStateOf<String?>(null)
        private set
    private var cursor = startCursor
    private var job: Job? = null

    /** A list that is already whole (the photos on a screen that does not load pages). */
    constructor(entries: List<PhotoEntry>) : this(null, { _, _ -> PhotoPage(emptyList()) }) {
        this.entries = entries
        done = true
    }

    /**
     * Asks for the next page; while one is on its way, that one is returned. Null when there is
     * nothing more to ask for. [refused] is called instead of keeping the error when it answers true.
     */
    fun more(vm: AppViewModel, refused: (ApiException) -> Boolean = { false }): Job? {
        job?.takeIf { it.isActive }?.let { return it }
        val client = vm.client ?: return null
        if (done) return null
        error = null
        return vm.viewModelScope.launch {
            try {
                val page = fetch(client, cursor)
                entries = entries + page.photos
                cursor = page.nextCursor
                done = cursor == null
            } catch (e: ApiException) {
                if (!refused(e)) {
                    error = e.code
                    vm.pageFailed(e, client)
                }
            }
        }.also { job = it }
    }
}

/** A video among the photos: played, not zoomed, and passed over by the slideshow. */
val PhotoEntry.isVideo: Boolean get() = item.kind == ItemKind.VIDEO

/** A cell of the grid: a month's heading, or a photo ([index] in the list). */
sealed interface PhotoCell {
    data class Month(val month: String) : PhotoCell
    data class Photo(val index: Int, val entry: PhotoEntry) : PhotoCell
}

/** The grid's cells: the photos in order, with a heading wherever the month changes. */
fun groupByMonth(entries: List<PhotoEntry>): List<PhotoCell> = buildList {
    var month: String? = null
    entries.forEachIndexed { index, entry ->
        val its = entry.takenAt.take(7)
        if (its != month) {
            month = its
            add(PhotoCell.Month(its))
        }
        add(PhotoCell.Photo(index, entry))
    }
}
