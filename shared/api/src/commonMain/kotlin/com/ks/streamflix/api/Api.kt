package com.ks.streamflix.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Version 1 of the StreamFlix API. Every path starts with [ApiV1.BASE]. */
object ApiV1 {
    const val VERSION = 1
    const val BASE = "/api/v1"
    const val INFO = "$BASE/info"
    const val SETUP = "$BASE/setup"
    const val LOGIN = "$BASE/login"
    const val LOGOUT = "$BASE/logout"
    const val LIBRARIES = "$BASE/libraries"
    const val ITEMS = "$BASE/items"

    /**
     * Added to [LIBRARIES] by an app that shows photo libraries. An app from before them cannot read
     * their kind, so the server lists them only when asked.
     */
    const val WITH_PHOTOS = "include=photos"

    /** Added to [LIBRARIES] by an app that shows songs libraries, as [WITH_PHOTOS] is for photos. */
    const val WITH_SONGS = "include=songs"

    /** Added to [LIBRARIES] by an app that shows music video libraries. */
    const val WITH_MUSIC_VIDEOS = "include=musicVideos"

    /** Added to [LIBRARIES] by an app that shows documents and files libraries. */
    const val WITH_DOCUMENTS = "include=documents"

    fun libraryScan(id: Long) = "$LIBRARIES/$id/scan"
    fun item(id: Long) = "$ITEMS/$id"
    fun stream(id: Long) = "$ITEMS/$id/stream"
    fun link(id: Long) = "$ITEMS/$id/link"

    /** The JSON settings both sides use: unknown fields are ignored, so a newer server stays readable. */
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}

@Serializable
data class ServerInfo(
    val name: String,
    val version: String,
    val apiVersion: Int = ApiV1.VERSION,
    /** True until the owner account has been created. */
    val setupNeeded: Boolean,
    /** A DEV build's server (specs/dev-variant.md). */
    val dev: Boolean = false,
    /** The server ID: SHA-256 (hex) of its public key, which paired devices pin. Empty from servers before 1.5. */
    val serverId: String = "",
    /** The home-network (TLS) port. */
    val port: Int = 0,
    /**
     * Which copy of this server ID runs, once it has been moved to another computer (phase 2, train
     * C; specs/backup-restore.md): a later move has a higher number. Left out when never moved.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val instance: Long? = null,
)

@Serializable
data class Credentials(val name: String, val password: String)

@Serializable
data class Session(val token: String, val user: User)

@Serializable
data class User(
    val id: Long,
    val name: String,
    val owner: Boolean,
    /**
     * Server only, never sent: the libraries the paired device making this request is limited to
     * (specs/device-permissions.md), whatever the user may see; null: no limit of the device's own.
     */
    @kotlinx.serialization.Transient val onlyLibraries: Set<Long>? = null,
)

@Serializable
enum class LibraryKind {
    @SerialName("movies") MOVIES,
    @SerialName("shows") SHOWS,
    @SerialName("photos") PHOTOS,
    /** Music: audio files and music videos. */
    @SerialName("songs") SONGS,
    /** Dedicated music videos library. */
    @SerialName("musicVideos") MUSIC_VIDEOS,
    /** Documents and general files. */
    @SerialName("documents") DOCUMENTS,
}

@Serializable
data class NewLibrary(val name: String, val kind: LibraryKind, val folders: List<String>)

@Serializable
data class Library(
    val id: Long,
    val name: String,
    val kind: LibraryKind,
    val folders: List<String>,
    val itemCount: Int,
)

@Serializable
data class ScanResult(
    val added: Int,
    val updated: Int,
    val removed: Int,
    val missingFolders: List<String> = emptyList(),
    /** Folders or files the server may not open (macOS privacy, file permissions); their items are kept. */
    val unreadableFolders: List<String> = emptyList(),
)

@Serializable
enum class ItemKind {
    @SerialName("movie") MOVIE,
    @SerialName("episode") EPISODE,
    @SerialName("photo") PHOTO,
    /** A phone video in a photo library: shown among the photos, played like any video. */
    @SerialName("video") VIDEO,
    /** An audio file in a Songs library. */
    @SerialName("song") SONG,
    /** A music video in a Songs or Music Videos library. */
    @SerialName("musicVideo") MUSIC_VIDEO,
    /** A document or general file in a Documents & Files library. */
    @SerialName("document") DOCUMENT,
}

@Serializable
data class Item(
    val id: Long,
    val libraryId: Long,
    val kind: ItemKind,
    val title: String,
    val year: Int? = null,
    /** For an episode: the series it belongs to. */
    val series: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val size: Long,
    /** The file's extension in lower case (`mkv`, `mp4`), for the client's direct-play decision. */
    val container: String,
    /** False while its drive or folder is not connected: it is listed as unavailable, never removed for that. */
    val available: Boolean = true,
)

@Serializable
data class ItemList(val items: List<Item>)

@Serializable
data class LibraryList(val libraries: List<Library>)

/**
 * A stream link a player can open without the sign-in header: [path] (relative to the server,
 * with its `key`) works for this one item until [expiresAt].
 */
@Serializable
data class StreamLink(val path: String, val expiresAt: Long)

/** The body of every error response. [code] is a key of the server's language files. */
@Serializable
data class ApiError(val code: String)

// ---- Details and images (core extension point; the data comes from metadata plugins) -------------

object DetailsApi {
    fun details(id: Long) = "${ApiV1.ITEMS}/$id/details"

    /** A [kind] image resized on the server to [width] pixels (rounded up to a fixed step). */
    fun image(id: Long, kind: ImageKind, width: Int) = "${ApiV1.ITEMS}/$id/image/${kind.name.lowercase()}?width=$width"
}

@Serializable
enum class ImageKind {
    @SerialName("poster") POSTER,
    @SerialName("backdrop") BACKDROP,
}

/** What metadata plugins know about an item, merged by the core (the first plugin with a value wins). */
@Serializable
data class ItemDetails(
    val itemId: Long,
    val title: String? = null,
    val plot: String? = null,
    val genres: List<String> = emptyList(),
    val rating: Double? = null,
    /** An age certification as the source writes it (`PG-13`, `UA`, `15`). */
    val certification: String? = null,
    /** The image kinds that exist for this item. */
    val images: List<ImageKind> = emptyList(),
    /** Where the data came from (plugin ids), for the attribution some sources need. */
    val sources: List<String> = emptyList(),
)
