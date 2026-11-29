package com.ks.streamflix.client.plugin

import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.PhotoEntry
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.client.plugin.photos.PhotoLibraryPage
import com.ks.streamflix.client.plugin.photos.PhotoList
import com.ks.streamflix.client.plugin.photos.PhotoViewerPage

/**
 * Plugin `photos` (pairs with the server plugin): a photo library's timeline by date taken, its
 * folders and albums, and the full-screen viewer with zoom and a slideshow. With a server that has
 * no timeline API the app's plain grid is shown, and the viewer still opens from it.
 * [pageSize] is how many photos one request asks for.
 */
class PhotosPlugin(private val pageSize: Int = PhotosApi.DEFAULT_LIMIT) : ClientPlugin {
    override val id = "photos"

    override fun install(context: ClientPluginContext) {
        context.addLibraryPage { library -> if (library.kind == LibraryKind.PHOTOS) PhotoLibraryPage(library, pageSize) else null }
        context.addItemPage { item, among ->
            if (item.kind != ItemKind.PHOTO) return@addItemPage null
            val photos = among.filter { it.kind == ItemKind.PHOTO && it.available }.ifEmpty { listOf(item) }
            // No date taken here: these photos come from the item list, not the timeline.
            PhotoViewerPage(PhotoList(photos.map { PhotoEntry(it, takenAt = "") }), photos.indexOfFirst { it.id == item.id }.coerceAtLeast(0))
        }
    }
}
