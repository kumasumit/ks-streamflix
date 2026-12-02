package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.AlbumSongs
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.api.Playlist
import com.ks.streamflix.api.PlaylistSongs
import com.ks.streamflix.api.SongAlbum
import com.ks.streamflix.api.SongArtist
import com.ks.streamflix.api.SongEntry
import com.ks.streamflix.api.SongFolder
import com.ks.streamflix.api.SongPage
import com.ks.streamflix.api.SongsApi
import com.ks.streamflix.api.User
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core
import java.nio.file.Paths
import java.security.MessageDigest

/** What the API answers. Every answer holds only what the user may see and what is available. */
internal class SongService(private val core: Core, private val store: SongStore, private val clock: () -> Long) {
    suspend fun libraries(user: User): List<Library> = core.access.visibleLibraries(user).filter { it.kind == LibraryKind.SONGS }

    /** The library [text] names among [user]'s songs libraries, or all of them when there is none. */
    suspend fun chosen(user: User, text: String?): List<Library> {
        val libraries = libraries(user)
        if (text == null) return libraries
        return listOf(libraries.firstOrNull { it.id == text.toLongOrNull() } ?: throw notFound("library.error.notFound"))
    }

    /** A song the user may see: its row and its item. */
    private class Seen(val row: Song, val item: Item)

    private suspend fun seen(user: User, libraries: List<Library>): List<Seen> = libraries.flatMap { library ->
        val items = core.access.visibleItems(user, library).filter { it.available }.associateBy { it.id }
        store.run { inLibrary(library.id).executeAsList() }.mapNotNull { row -> items[row.item_id]?.let { Seen(row, it) } }
    }

    private fun entry(s: Seen) = SongEntry(
        s.item, s.row.title, s.row.artist, s.row.album, s.row.disc?.toInt(), s.row.track?.toInt(), s.row.duration_ms,
    )

    /** An album and the songs in it, as the user sees them. */
    private suspend fun albumsWithSongs(user: User, libraries: List<Library>): List<Pair<SongAlbum, List<SongEntry>>> =
        libraries.flatMap { library ->
            val seen = seen(user, listOf(library)).associateBy { it.row.item_id }
            albumsOf(seen.values.map { it.row.toFile() }).map { album ->
                val songs = album.songs.map { entry(seen.getValue(it.itemId)) }
                // The first song with a cover of its own, else the first: its folder may have the picture.
                val cover = (album.songs.firstOrNull { it.facts.hasCover } ?: album.songs.first()).itemId
                SongAlbum(id("${library.id}\u0000${album.key}"), library.id, album.title, album.artist, album.year, songs.size, cover) to songs
            }
        }.sortedWith(compareBy({ it.first.artist.orEmpty().lowercase() }, { it.first.title.lowercase() }))

    private fun Song.toFile() = SongFile(
        Paths.get(root, path),
        SongFacts(title, artist, album_artist, album, disc?.toInt(), track?.toInt(), year?.toInt(), duration_ms, has_cover != 0L),
        item_id,
    )

    suspend fun albums(user: User, libraries: List<Library>, artist: String?): List<SongAlbum> =
        albumsWithSongs(user, libraries)
            .filter { (album, songs) -> artist == null || album.artist.equals(artist, true) || songs.any { it.artist.equals(artist, true) } }
            .map { it.first }

    suspend fun album(user: User, id: String): AlbumSongs {
        val (album, songs) = albumsWithSongs(user, libraries(user)).firstOrNull { it.first.id == id } ?: throw notFound(ALBUM_NOT_FOUND)
        return AlbumSongs(album, songs)
    }

    /** The artists the songs name, letter case aside; a song without one is under no artist. */
    suspend fun artists(user: User, libraries: List<Library>): List<SongArtist> {
        val albums = albumsWithSongs(user, libraries)
        data class Found(var name: String, val albums: MutableSet<String> = mutableSetOf(), var songs: Int = 0, var cover: Long = 0)
        val found = sortedMapOf<String, Found>()
        albums.forEach { (album, songs) ->
            songs.forEach { song ->
                val name = song.artist ?: return@forEach
                val artist = found.getOrPut(name.lowercase()) { Found(name, cover = album.coverItemId) }
                artist.albums += album.id
                artist.songs++
            }
        }
        return found.values.map { SongArtist(it.name, it.albums.size, it.songs, it.cover) }
    }

    /** One page of songs by title, of [artist] or of the folder [folder] (as [folders] names it) when given. */
    suspend fun songs(user: User, libraries: List<Library>, artist: String?, folder: String?, offset: String?, limit: String?): SongPage {
        fun number(text: String?, otherwise: Int) = text?.let { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: throw badRequest() } ?: otherwise
        val from = number(offset, 0)
        val count = number(limit, SongsApi.DEFAULT_LIMIT).coerceIn(1, SongsApi.MAX_LIMIT)
        var seen = seen(user, libraries)
        if (artist != null) seen = seen.filter { it.row.artist.equals(artist, true) }
        if (folder != null) {
            val library = libraries.singleOrNull() ?: throw badRequest()
            val (path, root) = folderNamed(library, folder)
            // In a folder the files' order, which numbered files keep.
            seen = seen.filter { it.row.folder == path && (root == null || it.row.root == root) }.sortedBy { it.row.path.lowercase() }
            if (seen.isEmpty()) throw notFound(ALBUM_NOT_FOUND)
        } else {
            seen = seen.sortedWith(compareBy({ it.row.title.lowercase() }, { it.row.item_id }))
        }
        val page = seen.drop(from).take(count)
        return SongPage(page.map(::entry), (from + page.size).takeIf { it < seen.size })
    }

    /** One song the user may see; anything else is "not found". */
    suspend fun song(user: User, itemId: Long): SongEntry =
        seen(user, libraries(user)).firstOrNull { it.item.id == itemId }?.let(::entry) ?: throw notFound("item.error.notFound")

    suspend fun folders(user: User, libraries: List<Library>): List<SongFolder> {
        val byId = libraries.associateBy { it.id }
        val groups = seen(user, libraries).sortedBy { it.row.path.lowercase() }.groupBy { Triple(it.row.library_id, it.row.folder, it.row.root) }
        val shared = groups.keys.groupingBy { it.first to it.second }.eachCount().filterValues { it > 1 }.keys
        return groups.map { (key, songs) ->
            val (libraryId, folder, root) = key
            val library = byId.getValue(libraryId)
            // Equal paths under two library folders stay apart, each named with its library folder.
            val name = if ((libraryId to folder) in shared) {
                "${folder.ifEmpty { library.name }} · ${Paths.get(root).fileName ?: root}"
            } else {
                folder.substringAfterLast('/').ifEmpty { library.name }
            }
            // A relative path never holds "//", so it marks the library folder's number.
            val id = if (library.folders.size > 1) "$folder//${library.folders.indexOf(root) + 1}" else folder
            SongFolder(libraryId, id, name, songs.size, (songs.firstOrNull { it.row.has_cover != 0L } ?: songs.first()).item.id)
        }.sortedWith(compareBy({ it.libraryId }, { it.folder.substringBefore("//").lowercase() }, { it.folder }))
    }

    /** The relative path and library folder [id] names; only compared with stored names, never used as a file path. */
    private fun folderNamed(library: Library, id: String): Pair<String, String?> {
        val number = if ("//" in id) id.substringAfter("//").toIntOrNull() ?: throw notFound(ALBUM_NOT_FOUND) else null
        if ((library.folders.size > 1) != (number != null)) throw notFound(ALBUM_NOT_FOUND)
        val root = number?.let { library.folders.getOrNull(it - 1) ?: throw notFound(ALBUM_NOT_FOUND) }
        return id.substringBefore("//") to root
    }

    // ---- Playlists: each user's own -----------------------------------------------------------------

    suspend fun playlists(user: User): List<Playlist> {
        val visible = seen(user, libraries(user)).mapTo(HashSet()) { it.item.id }
        return store.run {
            playlists(user.id).executeAsList().map { p ->
                val ids = playlistSongIds(p.id).executeAsList().filter { it in visible }
                Playlist(p.id, p.name, ids.size, ids.firstOrNull())
            }
        }
    }

    suspend fun playlist(user: User, id: Long): PlaylistSongs {
        val row = own(user, id)
        val seen = seen(user, libraries(user)).associateBy { it.item.id }
        val songs = store.run { playlistSongIds(id).executeAsList() }.mapNotNull { seen[it] }.map(::entry)
        return PlaylistSongs(Playlist(id, row.name, songs.size, songs.firstOrNull()?.item?.id), songs)
    }

    suspend fun create(user: User, name: String): Playlist {
        val clean = name(name)
        val id = store.run { transactionWithResult { insertPlaylist(user.id, clean, clock()); lastId().executeAsOne() } }
        return Playlist(id, clean, 0)
    }

    suspend fun rename(user: User, id: Long, name: String) {
        own(user, id)
        val clean = name(name)
        store.run { renamePlaylist(clean, id) }
    }

    suspend fun delete(user: User, id: Long) {
        own(user, id)
        store.run { deletePlaylist(id) }
    }

    /** Adds [itemIds] at the end; with [replace], they become the playlist, in that order. */
    suspend fun put(user: User, id: Long, itemIds: List<Long>, replace: Boolean) {
        own(user, id)
        if (itemIds.size > SongsApi.MAX_PLAYLIST) throw badRequest()
        // All are checked before any is stored.
        val songs = libraries(user).mapTo(HashSet()) { it.id }
        itemIds.forEach { if (core.access.item(user, it).libraryId !in songs) throw notFound("item.error.notFound") }
        // Songs the user cannot see now (a drive unplugged) are not lost when the order is set.
        val hidden = if (!replace) emptyList() else {
            val visible = seen(user, libraries(user)).mapTo(HashSet()) { it.item.id }
            store.run { playlistSongIds(id).executeAsList() }.filter { it !in visible && it !in itemIds }
        }
        val kept = if (replace) emptyList() else store.run { playlistSongIds(id).executeAsList() }
        val added = (itemIds + hidden).distinct().filter { it !in kept }
        if (kept.size + added.size > SongsApi.MAX_PLAYLIST) throw badRequest()
        store.run {
            transaction {
                if (replace) clearPlaylist(id)
                // Positions only order the songs; gaps after a removal do no harm.
                var position = lastPosition(id).executeAsOne()
                added.forEach { addToPlaylist(id, it, ++position) }
            }
        }
    }

    suspend fun remove(user: User, id: Long, itemId: Long) {
        own(user, id)
        store.run { removeFromPlaylist(id, itemId) }
    }

    suspend fun forgetUser(userId: Long) = store.run { deleteUserPlaylists(userId) }

    /** Another user's playlist is "not found". */
    private suspend fun own(user: User, id: Long) =
        store.run { playlist(id, user.id).executeAsOneOrNull() } ?: throw notFound(PLAYLIST_NOT_FOUND)

    private fun name(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 100) throw DomainException("songs.error.playlistName", DomainException.Kind.BAD_REQUEST)
        return clean
    }

    private fun id(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    fun notFound(code: String) = DomainException(code, DomainException.Kind.NOT_FOUND)
    fun badRequest() = DomainException("api.error.badRequest", DomainException.Kind.BAD_REQUEST)

    companion object {
        const val ALBUM_NOT_FOUND = "songs.error.albumNotFound"
        const val PLAYLIST_NOT_FOUND = "songs.error.playlistNotFound"
    }
}
