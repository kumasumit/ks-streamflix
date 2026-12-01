package com.ks.streamflix.client.plugin

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.plugin.songs.SongsLibraryPage

/**
 * Plugin `songs` (pairs with the server plugin): a songs library's albums, artists, songs, folders
 * and playlists. Songs play in the app's player, whose Previous and Next move through the list
 * they were started from. With a server that has no songs API the app's plain grid is shown.
 */
class SongsPlugin : ClientPlugin {
    override val id = "songs"

    override fun install(context: ClientPluginContext) {
        context.addLibraryPage { library -> if (library.kind == LibraryKind.SONGS) SongsLibraryPage(library) else null }
    }
}
