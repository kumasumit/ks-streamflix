package com.ks.streamflix.client.net

import com.ks.streamflix.api.ApiError
import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ContinueList
import com.ks.streamflix.api.Credentials
import com.ks.streamflix.api.PhotoAlbum
import com.ks.streamflix.api.PhotoAlbumList
import com.ks.streamflix.api.PhotoFolder
import com.ks.streamflix.api.PhotoFolderList
import com.ks.streamflix.api.PhotoMonth
import com.ks.streamflix.api.PhotoMonths
import com.ks.streamflix.api.PhotoPage
import com.ks.streamflix.api.PhotosApi
import com.ks.streamflix.api.AlbumSongs
import com.ks.streamflix.api.Playlist
import com.ks.streamflix.api.PlaylistItems
import com.ks.streamflix.api.PlaylistList
import com.ks.streamflix.api.PlaylistName
import com.ks.streamflix.api.PlaylistSongs
import com.ks.streamflix.api.SongAlbum
import com.ks.streamflix.api.SongAlbumList
import com.ks.streamflix.api.SongArtist
import com.ks.streamflix.api.SongArtistList
import com.ks.streamflix.api.SongEntry
import com.ks.streamflix.api.SongFolder
import com.ks.streamflix.api.SongFolderList
import com.ks.streamflix.api.SongPage
import com.ks.streamflix.api.SongsApi
import com.ks.streamflix.api.PlaybackDecision
import com.ks.streamflix.api.PlaybackMarks
import com.ks.streamflix.api.PlaybackMarksApi
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.api.TranscodeApi
import com.ks.streamflix.api.DetailsApi
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.ItemDetails
import com.ks.streamflix.api.MediaInfo
import com.ks.streamflix.api.MediaInfoApi
import com.ks.streamflix.api.SubtitleList
import com.ks.streamflix.api.SubtitleTrack
import com.ks.streamflix.api.SubtitlesApi
import com.ks.streamflix.api.DiscoveryApi
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.SignedEndpoints
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemList
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryList
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.ProfileList
import com.ks.streamflix.api.ProfileSelect
import com.ks.streamflix.api.ProfileSession
import com.ks.streamflix.api.ProfilesApi
import com.ks.streamflix.api.ProgressList
import com.ks.streamflix.api.ProgressUpdate
import com.ks.streamflix.api.ServerInfo
import com.ks.streamflix.api.Session
import com.ks.streamflix.api.StreamLink
import com.ks.streamflix.api.WatchProgress
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.api.WatchedUpdate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.encodeToString

/** One HTTP exchange; each platform provides it ([HttpTransport]). */
class HttpResponse(val status: Int, val bytes: ByteArray) {
    val body: String get() = bytes.decodeToString()
}

/** The platform's HTTP, as small as the client needs. Blocking calls are moved off the main thread by the implementation. */
interface HttpTransport {
    suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse
}

/** An answer the server refused. [code] is a key of the server's language files, or `client.error.*`. */
class ApiException(val status: Int, val code: String, cause: Throwable? = null) : Exception("$status $code", cause)

/** A server address, normalised: `scheme://host:port` with no slash at the end ([scheme] when none is typed). */
fun normaliseServer(input: String, defaultPort: Int = DiscoveryApi.PORT, scheme: String = "http"): String? {
    var s = input.trim().trimEnd('/')
    if (s.isEmpty()) return null
    if (!s.startsWith("http://") && !s.startsWith("https://")) s = "$scheme://$s"
    val hostPart = s.substringAfter("://").substringBefore('/')
    if (hostPart.isEmpty()) return null
    if (':' !in hostPart.substringAfterLast(']')) s = s.replaceFirst(hostPart, "$hostPart:$defaultPort")
    return s
}

/** `?a=1&b=x%20y`, leaving out the null values. */
internal fun query(vararg values: Pair<String, String?>): String =
    values.mapNotNull { (name, value) -> value?.let { "$name=${percentEncode(it)}" } }.joinToString("&", prefix = "?")

/** Everything but RFC 3986's unreserved characters, as UTF-8 bytes (a folder's name may hold anything). */
internal fun percentEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt().toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c)
        else append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
    }
}

/** The StreamFlix API, for the apps. */
internal const val IMAGE_RETRY_MILLIS = 300L

class StreamflixClient(
    transport: HttpTransport,
    server: String,
    var token: String? = null,
    /** The saved server this speaks to, with several servers (phase 2, train B); else null. */
    val serverKey: String? = null,
) {
    /** What carries the requests: for a paired server that moved, the one pinned to its key. */
    var transport: HttpTransport = transport
        internal set

    /** Where the server is asked. It moves between the home and away addresses of the one server (train D). */
    var server: String = server
        internal set

    /** What tells this server's pictures from another's in a cache. */
    val cacheKey: String get() = serverKey?.let { "$it|$server" } ?: server


    /** The chosen viewing profile's session on [server] (phase 2, train B), sent with every request. */
    var profileSession: String? = null

    /** True when [token] is a paired device's credential, not a session of this computer. */
    val isDevice: Boolean get() = token?.startsWith(PairingApi.CREDENTIAL_PREFIX) == true

    // Viewing profiles (plugin `users` on the server, phase 2 train B).

    /** The profiles this device may use, or null when the server has none (it answers 404). */
    suspend fun profiles(): ProfileList? =
        try {
            get<ProfileList>(ProfilesApi.BASE)
        } catch (e: ApiException) {
            if (e.status != 404) throw e
            null
        }

    /** Watches as profile [id] from now on. */
    suspend fun selectProfile(id: Long, pin: String?): Profile =
        send<ProfileSession>("POST", ProfilesApi.session(id), ApiV1.json.encodeToString(ProfileSelect(pin))).also { profileSession = it.token }.profile

    /** Leaves the profile on the server, ending its streams there; the device stays paired. */
    suspend fun endProfileSession() {
        if (profileSession == null) return
        runCatching { raw("DELETE", ProfilesApi.SESSION, null) }
        profileSession = null
    }

    suspend fun info(): ServerInfo = get(ApiV1.INFO)
    /** The server's signed addresses (plugin `remote-access`, phase 2 train D), for a paired device. */
    suspend fun endpoints(): SignedEndpoints = get(EndpointsApi.BASE)
    suspend fun signIn(name: String, password: String): Session =
        send<Session>("POST", ApiV1.LOGIN, ApiV1.json.encodeToString(Credentials(name, password))).also { token = it.token }
    suspend fun signOut() {
        if (profileSession != null) runCatching { raw("DELETE", ProfilesApi.SESSION, null) }
        runCatching { raw("POST", ApiV1.LOGOUT, null) }
        token = null
        profileSession = null
    }
    suspend fun libraries(): List<Library> =
        get<LibraryList>("${ApiV1.LIBRARIES}?${ApiV1.WITH_PHOTOS}&${ApiV1.WITH_SONGS}&${ApiV1.WITH_MUSIC_VIDEOS}&${ApiV1.WITH_DOCUMENTS}").libraries

    // Pairing (specs/plan-phase1-security.md): the two J-PAKE steps; the crypto is the platform's.
    suspend fun pairStart(body: com.ks.streamflix.api.PairStart): com.ks.streamflix.api.PairStarted =
        send("POST", com.ks.streamflix.api.PairingApi.START, ApiV1.json.encodeToString(body))
    suspend fun pairFinish(body: com.ks.streamflix.api.PairFinish): com.ks.streamflix.api.PairDone =
        send("POST", com.ks.streamflix.api.PairingApi.FINISH, ApiV1.json.encodeToString(body))
    suspend fun items(libraryId: Long): List<Item> = get<ItemList>("${ApiV1.ITEMS}?library=$libraryId").items
    suspend fun item(id: Long): Item = get(ApiV1.item(id))
    suspend fun streamLink(id: Long): String = server + send<StreamLink>("POST", ApiV1.link(id), null).path

    /** The stream URL for a player that sends [authHeaders]. */
    fun streamUrl(id: Long) = server + ApiV1.stream(id)

    /** A document's bytes, to read in the app (the caller checks its size first). */
    suspend fun document(id: Long): ByteArray = bytes("GET", ApiV1.stream(id))
    val authHeaders: Map<String, String> get() = token?.let { t ->
        mapOf("Authorization" to "Bearer $t") + listOfNotNull(profileSession?.let { ProfilesApi.SESSION_HEADER to it })
    } ?: emptyMap()

    // Plugin `watch-state` on the server. A server without it answers 404, which callers treat as "no data".
    suspend fun continueWatching() = get<ContinueList>(WatchStateApi.CONTINUE).items
    suspend fun progress(libraryId: Long) = get<ProgressList>(WatchStateApi.progress(libraryId)).progress
    suspend fun saveProgress(id: Long, positionMs: Long, durationMs: Long): WatchProgress =
        send("PUT", WatchStateApi.item(id), ApiV1.json.encodeToString(ProgressUpdate(positionMs, durationMs)))
    suspend fun setWatched(id: Long, watched: Boolean): WatchProgress =
        send("POST", WatchStateApi.watched(id), ApiV1.json.encodeToString(WatchedUpdate(watched)))

    // Details and images (the core merges what metadata plugins know).
    suspend fun details(id: Long): ItemDetails = get(DetailsApi.details(id))
    /** The image bytes, or null when the item has none. */
    suspend fun image(id: Long, kind: ImageKind, width: Int): ByteArray? {
        // SF-060: one try again after a failed connection or a slow answer (a home server that is slow to wake, or a stale
        // kept-alive connection); only "not found" means there is no picture.
        var attempt = 0
        while (true) {
            try {
                return bytes("GET", DetailsApi.image(id, kind, width))
            } catch (e: ApiException) {
                if (e.status == 404) return null
                if (e.status != 0 || ++attempt > 1) throw e
                kotlinx.coroutines.delay(IMAGE_RETRY_MILLIS)
            }
        }
    }

    /** Profile avatar bytes, or null when the profile has no picture or the server predates avatars. */
    suspend fun profileAvatar(id: Long, version: String? = null): ByteArray? {
        val path = ProfilesApi.avatar(id) + (version?.let { "?v=${percentEncode(it)}" } ?: "")
        var attempt = 0
        while (true) {
            try {
                return bytes("GET", path)
            } catch (e: ApiException) {
                if (e.status == 404) return null
                if (e.status != 0 || ++attempt > 1) throw e
                kotlinx.coroutines.delay(IMAGE_RETRY_MILLIS)
            }
        }
    }

    // Plugins `media-info` and `subtitles` on the server.
    suspend fun mediaInfo(id: Long): MediaInfo = get(MediaInfoApi.item(id))
    suspend fun subtitles(id: Long): List<SubtitleTrack> = get<SubtitleList>(SubtitlesApi.list(id)).tracks
    fun url(path: String) = server + path

    // Plugin `transcode` on the server.
    suspend fun playback(id: Long, request: PlaybackRequest): PlaybackDecision =
        send("POST", TranscodeApi.playback(id), ApiV1.json.encodeToString(request))
    suspend fun stopSession(sessionId: String) { runCatching { raw("DELETE", TranscodeApi.session(sessionId), null) } }

    // Plugin `playback-marks` on the server (phase 2, train A).
    suspend fun playbackMarks(id: Long): PlaybackMarks = get(PlaybackMarksApi.item(id))

    // Plugin `photos` on the server. A server without this API answers 404: the apps then show a plain grid.
    suspend fun photoTimeline(libraryId: Long, cursor: String? = null, limit: Int = PhotosApi.DEFAULT_LIMIT): PhotoPage =
        get(PhotosApi.TIMELINE + query("library" to libraryId.toString(), "cursor" to cursor, "limit" to limit.toString()))
    suspend fun photoMonths(libraryId: Long): List<PhotoMonth> = get<PhotoMonths>(PhotosApi.MONTHS + query("library" to libraryId.toString())).months
    suspend fun photoFolders(libraryId: Long): List<PhotoFolder> = get<PhotoFolderList>(PhotosApi.FOLDERS + query("library" to libraryId.toString())).folders
    suspend fun folderPhotos(libraryId: Long, folder: String, cursor: String? = null, limit: Int = PhotosApi.DEFAULT_LIMIT): PhotoPage =
        get(PhotosApi.FOLDER_PHOTOS + query("library" to libraryId.toString(), "folder" to folder, "cursor" to cursor, "limit" to limit.toString()))
    suspend fun photoAlbums(): List<PhotoAlbum> = get<PhotoAlbumList>(PhotosApi.ALBUMS).albums
    suspend fun albumPhotos(albumId: Long, cursor: String? = null, limit: Int = PhotosApi.DEFAULT_LIMIT): PhotoPage =
        get(PhotosApi.albumPhotos(albumId) + query("cursor" to cursor, "limit" to limit.toString()))

    // Plugin `songs` on the server.
    suspend fun songAlbums(libraryId: Long): List<SongAlbum> = get<SongAlbumList>(SongsApi.ALBUMS + query("library" to libraryId.toString())).albums
    suspend fun albumSongs(id: String): List<SongEntry> = get<AlbumSongs>(SongsApi.album(percentEncode(id))).songs
    suspend fun songArtists(libraryId: Long): List<SongArtist> = get<SongArtistList>(SongsApi.ARTISTS + query("library" to libraryId.toString())).artists
    suspend fun songs(libraryId: Long, artist: String? = null, folder: String? = null, offset: Int = 0): SongPage =
        get(SongsApi.SONGS + query("library" to libraryId.toString(), "artist" to artist, "folder" to folder, "offset" to offset.toString()))
    suspend fun song(itemId: Long): SongEntry = get(SongsApi.song(itemId))
    suspend fun songFolders(libraryId: Long): List<SongFolder> = get<SongFolderList>(SongsApi.FOLDERS + query("library" to libraryId.toString())).folders
    suspend fun playlists(): List<Playlist> = get<PlaylistList>(SongsApi.PLAYLISTS).playlists
    suspend fun createPlaylist(name: String): Playlist = send("POST", SongsApi.PLAYLISTS, ApiV1.json.encodeToString(PlaylistName(name)))
    suspend fun deletePlaylist(id: Long) { raw("DELETE", SongsApi.playlist(id), null) }
    suspend fun playlistSongs(id: Long): PlaylistSongs = get(SongsApi.playlistSongs(id))
    suspend fun addToPlaylist(id: Long, itemId: Long): PlaylistSongs =
        send("POST", SongsApi.playlistSongs(id), ApiV1.json.encodeToString(PlaylistItems(listOf(itemId))))
    suspend fun removeFromPlaylist(id: Long, itemId: Long) { raw("DELETE", SongsApi.playlistSong(id, itemId), null) }

    private suspend inline fun <reified T> get(path: String): T = send("GET", path, null)

    private suspend inline fun <reified T> send(method: String, path: String, body: String?): T =
        ApiV1.json.decodeFromString(raw(method, path, body))

    private suspend fun raw(method: String, path: String, body: String?): String = bytes(method, path, body).decodeToString()

    private suspend fun bytes(method: String, path: String, body: String? = null): ByteArray {
        val headers = buildMap {
            putAll(authHeaders)
            if (body != null) put("Content-Type", "application/json")
        }
        val response = try {
            transport.request(method, server + path, headers, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // SF-060: the real cause stays on the exception (a log or a test shows it), not only the code.
            throw ApiException(0, "client.error.unreachable", e)
        }
        if (response.status !in 200..299) {
            val code = runCatching { ApiV1.json.decodeFromString<ApiError>(response.body).code }.getOrNull() ?: "common.error.generic"
            throw ApiException(response.status, code)
        }
        return response.bytes
    }
}
