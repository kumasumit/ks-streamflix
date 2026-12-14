package com.ks.streamflix.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Plugin `watch-state`: progress, watched, continue watching (per user). */
object WatchStateApi {
    const val BASE = "${ApiV1.BASE}/plugins/watch-state"
    const val CONTINUE = "$BASE/continue"
    fun progress(libraryId: Long) = "$BASE/progress?library=$libraryId"
    fun item(id: Long) = "$BASE/items/$id"
    fun watched(id: Long) = "$BASE/items/$id/watched"

    /** At or past this share of the duration an item counts as watched. */
    const val WATCHED_SHARE = 0.9
}

@Serializable
data class WatchProgress(val itemId: Long, val positionMs: Long, val durationMs: Long, val watched: Boolean, val updatedAt: Long)

@Serializable
data class ProgressUpdate(val positionMs: Long, val durationMs: Long)

@Serializable
data class WatchedUpdate(val watched: Boolean)

@Serializable
data class ProgressList(val progress: List<WatchProgress>)

@Serializable
data class ContinueItem(val item: Item, val progress: WatchProgress)

@Serializable
data class ContinueList(val items: List<ContinueItem>)

/** Plugin `discovery`: a client sends [QUESTION] as a UDP broadcast to [PORT]; servers answer with a [DiscoveryAnswer] in JSON. */
object DiscoveryApi {
    const val PORT = 8742
    /** A DEV build's server and apps use their own port, so they never find or answer production ones. */
    const val DEV_PORT = 8752
    const val QUESTION = "KS-STREAMFLIX-WHO-IS-THERE/1"
}

@Serializable
data class DiscoveryAnswer(
    val name: String,
    /** The TLS port. */
    val port: Int,
    val version: String,
    val apiVersion: Int = ApiV1.VERSION,
    /** The server ID to pin (SHA-256 of its public key); empty from servers before 1.5, which have no TLS. */
    val serverId: String = "",
    /** As [ServerInfo.instance]; left out when the server was never moved. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val instance: Long? = null,
)

/**
 * Plugin `remote-access` (phase 2, train D; specs/endpoints.md): where the server answers, signed
 * with its identity key. Only for a paired device, by its credential.
 */
object EndpointsApi {
    const val BASE = "${ApiV1.BASE}/plugins/remote-access/endpoints"

    /** Signed before the payload, so the signature stands for nothing else this key signs. */
    const val SIGNED_PREFIX = "KS-STREAMFLIX-ENDPOINTS/1\n"

    /** How long a list may be used; a longer one is refused. */
    const val LIFETIME_MILLIS = 30L * 24 * 3600 * 1000

    const val MAX_HOME = 8
    const val MAX_REMOTE = 4
}

/** The addresses (`host:port`, an IPv6 host in brackets) of the server [serverId], all over TLS with its key. */
@Serializable
data class EndpointList(
    val serverId: String,
    /** Higher in every later list: an app never goes back to an earlier one. */
    val sequence: Long,
    val issuedAt: Long,
    val expiresAt: Long,
    val home: List<String>,
    /** From outside the home: empty while remote access is off or this device may not use it. */
    val remote: List<String> = emptyList(),
)

/** An [EndpointList] as JSON ([payload]) with the server's public key (DER, Base64) and its ECDSA signature (Base64). */
@Serializable
data class SignedEndpoints(val payload: String, val publicKey: String, val signature: String)

/** Plugin `media-info`: what ffprobe reads from a file. */
object MediaInfoApi {
    const val BASE = "${ApiV1.BASE}/plugins/media-info"
    const val STATUS = "$BASE/status"
    fun item(id: Long) = "$BASE/items/$id"
}

@Serializable
data class MediaInfo(
    val itemId: Long,
    val durationMs: Long? = null,
    val container: String? = null,
    val bitrate: Long? = null,
    val video: VideoStream? = null,
    val audio: List<AudioStream> = emptyList(),
    val subtitles: List<SubtitleStream> = emptyList(),
    /** A Matroska / WebM file whose track list comes after its first Cluster (SF-075): Media3 cannot open it as it is. */
    val tracksAfterClusters: Boolean = false,
)

@Serializable
data class VideoStream(val codec: String, val width: Int, val height: Int, val frameRate: Double? = null, val hdr: Boolean = false)

@Serializable
data class AudioStream(
    val index: Int,
    val codec: String,
    val channels: Int? = null,
    val language: String? = null,
    val title: String? = null,
    val default: Boolean = false,
    /** The track carries Dolby Atmos. */
    val atmos: Boolean = false,
)

@Serializable
data class SubtitleStream(val index: Int, val codec: String, val language: String? = null, val title: String? = null, val forced: Boolean = false, val default: Boolean = false)

/** Whether the server found FFmpeg; without it media details and embedded subtitles are off. */
@Serializable
data class ToolStatus(val ffprobe: Boolean, val ffmpeg: Boolean, val version: String? = null)

/** Plugin `subtitles`: side-car files and embedded text tracks, served as WebVTT. */
object SubtitlesApi {
    const val BASE = "${ApiV1.BASE}/plugins/subtitles"
    fun list(id: Long) = "$BASE/items/$id"
    fun track(id: Long, trackId: String) = "$BASE/items/$id/tracks/$trackId.vtt"
}

@Serializable
data class SubtitleTrack(
    /** Stable within the item: `file-<n>` for a side-car file, `stream-<index>` for an embedded track. */
    val id: String,
    val language: String? = null,
    val label: String,
    val forced: Boolean = false,
    val default: Boolean = false,
    /** Path of the WebVTT, relative to the server; empty for a picture track, which is burned in instead. */
    val path: String,
    /** A picture track (PGS, DVD): shown by transcoding with it burned into the video. */
    val burnIn: Boolean = false,
    /** The ffprobe index of an embedded track. */
    val streamIndex: Int? = null,
)

@Serializable
data class SubtitleList(val tracks: List<SubtitleTrack>)

/** Plugin `tmdb`: settings (owner only). The key is never sent back. */
object TmdbApi {
    const val BASE = "${ApiV1.BASE}/plugins/tmdb"
    const val SETTINGS = "$BASE/settings"
}

@Serializable
data class TmdbSettings(val enabled: Boolean, val hasKey: Boolean, val language: String = "en-US")

@Serializable
data class TmdbSettingsUpdate(val enabled: Boolean, val apiKey: String? = null, val language: String? = null)

/** Plugin `transcode`: direct play, remux or transcode, decided from what the client can play. */
object TranscodeApi {
    const val BASE = "${ApiV1.BASE}/plugins/transcode"
    const val STATUS = "$BASE/status"
    fun playback(id: Long) = "$BASE/items/$id/playback"
    fun session(sessionId: String) = "$BASE/sessions/$sessionId"
}

/**
 * What a client can play. Containers are file extensions (`mp4`, `mkv`); codecs are ffprobe's
 * names (`h264`, `hevc`, `aac`, `eac3`).
 */
@Serializable
data class DeviceProfile(
    val containers: List<String>,
    val videoCodecs: List<String>,
    val audioCodecs: List<String>,
    val maxHeight: Int = 2160,
    val maxBitrate: Long = 120_000_000,
    /**
     * Plays a Matroska / WebM file whose track list comes after its Clusters (libVLC does; Media3,
     * on Android and Google TV, does not). False when not sent, so older clients get a remux (SF-075).
     */
    val lateMatroskaTracks: Boolean = false,
)

@Serializable
data class PlaybackRequest(
    val profile: DeviceProfile,
    val startMs: Long = 0,
    /** An image subtitle stream (ffprobe index) to burn into the video; forces transcoding. */
    val burnSubtitleIndex: Int? = null,
    /** The device could not play what it was given: transcode, whatever [profile] says. */
    val convert: Boolean = false,
    /** The audio stream (ffprobe index) the viewer chose; null: the file's default. */
    val audioStreamIndex: Int? = null,
)

@Serializable
enum class PlayMethod {
    @SerialName("direct") DIRECT,
    @SerialName("remux") REMUX,
    @SerialName("transcode") TRANSCODE,
}

@Serializable
data class PlaybackDecision(
    val method: PlayMethod,
    /** Path to play, relative to the server: the file itself for DIRECT, an HLS playlist otherwise. */
    val path: String,
    val sessionId: String? = null,
    /** Where the stream starts in the item (ms); positions in the HLS stream count from here. */
    val startMs: Long = 0,
    val durationMs: Long? = null,
    /** Why it was not direct play: `container`, `layout` (track list after the media), `video`, `audio`, `height`, `bitrate`, `subtitles`. */
    val reasons: List<String> = emptyList(),
)

@Serializable
data class TranscodeStatus(val ffmpeg: Boolean, val encoder: String, val running: Int, val maxRunning: Int)

/** Plugin `users`: more users, the libraries each one sees, an age limit (owner only, except changing one's own password). */
object UsersApi {
    const val BASE = "${ApiV1.BASE}/plugins/users"
    const val ME_PASSWORD = "$BASE/me/password"
    fun user(id: Long) = "$BASE/$id"
}

@Serializable
data class UserSettings(
    val id: Long,
    val name: String,
    val owner: Boolean,
    /** The libraries this user sees; null for all. */
    val libraries: List<Long>? = null,
    /** The highest age certification this user sees (for example 12); null for no limit. */
    val maxAge: Int? = null,
    /** With an age limit: hide items that have no certification. */
    val blockUnrated: Boolean = false,
    /** Profile picture version hash (`img-...`) or preset id (`preset:...`); null when unset. */
    val avatar: String? = null,
    /** The name in other languages ([ProfileNames]); empty when there is none. */
    val displayNames: Map<String, String> = emptyMap(),
)

@Serializable
data class UserList(val users: List<UserSettings>)

@Serializable
data class NewUser(val name: String, val password: String, val libraries: List<Long>? = null, val maxAge: Int? = null, val blockUnrated: Boolean = false)

@Serializable
data class UserUpdate(
    val libraries: List<Long>? = null,
    val maxAge: Int? = null,
    val blockUnrated: Boolean = false,
    val password: String? = null,
    /** Names in other languages to change ([ProfileNames]): each language given is set, an empty name removes it, the others stay; null: none. */
    val displayNames: Map<String, String>? = null,
)

@Serializable
data class PasswordChange(val current: String, val new: String)

/**
 * Viewing profiles (plugin `users`, phase 2 train B; specs/viewing-profiles.md). The users are the
 * profiles, with the same IDs. A paired device asks which profiles it may use, chooses one and gets
 * a short-lived profile session, which it sends in [SESSION_HEADER] with its credential on every
 * request. A server without profiles answers 404 on [BASE].
 */
object ProfilesApi {
    const val BASE = "${UsersApi.BASE}/profiles"
    /** `DELETE`: the device stops watching as its chosen profile. */
    const val SESSION = "$BASE/session"
    const val SESSION_HEADER = "X-StreamFlix-Profile"
    /** The error code of a device's request without a live profile session: choose a profile. */
    const val SELECT_ERROR = "profiles.error.select"
    const val PIN_MIN = 4
    const val PIN_MAX = 8
    /** Maximum uploaded profile picture size in bytes (5 MB). */
    const val AVATAR_MAX_BYTES = 5 * 1024 * 1024
    /** Built-in avatar color presets (`preset:<name>` -> 24-bit RGB hex). */
    val AVATAR_PRESETS: List<Pair<String, Int>> = listOf(
        "preset:coral" to 0xE05A47,
        "preset:amber" to 0xD97706,
        "preset:emerald" to 0x059669,
        "preset:teal" to 0x0D9488,
        "preset:sky" to 0x0284C7,
        "preset:indigo" to 0x4F46E5,
        "preset:violet" to 0x7C3AED,
        "preset:rose" to 0xE11D48,
    )
    /** RGB color for a preset id, or a deterministic fallback color from [id] and [name]. */
    fun avatarColor(avatar: String?, id: Long, name: String): Int {
        if (avatar != null) {
            AVATAR_PRESETS.firstOrNull { it.first == avatar }?.let { return it.second }
        }
        val seed = ((id * 31L) + name.lowercase().hashCode()).let { if (it < 0) -it else it }
        return AVATAR_PRESETS[(seed % AVATAR_PRESETS.size).toInt()].second
    }
    /** `GET` the profile picture (`256×256` JPEG or preset PNG); `404` when unset. */
    fun avatar(id: Long) = "$BASE/$id/avatar"
    /** `POST` a [ProfileSelect]: a profile session. */
    fun session(id: Long) = "$BASE/$id/session"
    /** The administrator: `PUT` a [ProfilePin]. */
    fun pin(id: Long) = "$BASE/$id/pin"
    /** The administrator: `PUT` a [DeviceProfiles] for a paired device. */
    fun device(id: Long) = "$BASE/devices/$id"
    /** The administrator: `PUT` a [DeviceName]. */
    fun deviceName(id: Long) = "${device(id)}/name"
    /** The administrator: `PUT` a [DevicePermissions]. */
    fun devicePermissions(id: Long) = "${device(id)}/permissions"
}

/**
 * A profile a device may use; [pin]: choosing it asks for its PIN; [avatar]: version hash or preset id.
 * [displayNames]: its name in other languages (language code to name, for example `{"hi": "आरव"}`); [owner]: the server's owner;
 * [kids]: a kids profile (specs/settings-page.md). Every field after [name] is optional both ways: an older server sends none of them.
 */
@Serializable
data class Profile(
    val id: Long,
    val name: String,
    val pin: Boolean = false,
    val avatar: String? = null,
    val displayNames: Map<String, String> = emptyMap(),
    val owner: Boolean = false,
    val kids: Boolean = false,
) {
    /** The name to show in [language] (a language code such as `hi`): its display name there, else the main name. */
    fun shownName(language: String): String = ProfileNames.shown(name, displayNames, language)
}

/** A profile's display names in other languages (specs/settings-page.md, "Display names in other languages"). */
object ProfileNames {
    /** The languages a profile may have a display name in, besides its main (English) name. */
    val LANGUAGES = setOf("hi")
    const val MAX_LENGTH = 60
    /** A profile other than the owner's with an age limit of this or less is a kids profile. */
    const val KIDS_MAX_AGE = 12

    /** [displayNames]' name for [language] when it is not blank, else [name]. */
    fun shown(name: String, displayNames: Map<String, String>, language: String): String =
        displayNames[language.substringBefore('-').substringBefore('_').lowercase()]?.trim()?.takeIf { it.isNotEmpty() } ?: name

    fun isKids(owner: Boolean, maxAge: Int?): Boolean = !owner && maxAge != null && maxAge <= KIDS_MAX_AGE
}

/** [device]: the asking device's name on the server, which the administrator may change. */
@Serializable
data class ProfileList(val profiles: List<Profile>, val device: String? = null)

@Serializable
data class ProfileSelect(val pin: String? = null)

@Serializable
data class ProfileSession(val token: String, val profile: Profile)

/** A new PIN of 4 to 8 digits; null removes it. */
@Serializable
data class ProfilePin(val pin: String? = null)

/** The profiles a device may use. The profile it was paired for is always one of them. */
@Serializable
data class DeviceProfiles(val profiles: List<Long>)

@Serializable
data class DeviceName(val name: String)

/**
 * What a paired device may do besides choosing profiles. [libraries]: the only ones it may see,
 * within what its profile may see; null: no limit of its own. [remote]: may connect from outside the
 * home network, once remote access exists.
 */
@Serializable
data class DevicePermissions(val libraries: List<Long>? = null, val remote: Boolean = false)

/**
 * Plugin `photos`: the timeline by date taken (newest first), folders as albums, and albums made on
 * the server. Everyone gets only what they may see; only the owner, on the server computer, changes albums.
 */
object PhotosApi {
    const val BASE = "${ApiV1.BASE}/plugins/photos"
    const val DEFAULT_LIMIT = 100
    const val MAX_LIMIT = 500
    /** The most photos one request adds to an album. */
    const val MAX_ADD = 1000

    /** GET [PhotoPage]; `limit`, `cursor` (the last page's `nextCursor`) and `library` are optional. */
    const val TIMELINE = "$BASE/timeline"
    /**
     * A [TIMELINE] cursor that starts at the newest photo of [month] (`YYYY-MM`), for jumping to a
     * month: a cursor is the last photo given (`<date>_<id>`), and `~` sorts after every day of the month.
     */
    fun monthCursor(month: String) = "$month~_${Long.MAX_VALUE}"
    /** GET [PhotoMonths]; `library` is optional. */
    const val MONTHS = "$BASE/months"
    /** GET [PhotoFolderList]; `library` is optional. */
    const val FOLDERS = "$BASE/folders"
    /** GET [PhotoPage] of one folder: `library` and `folder` (URL-encoded) are required. */
    const val FOLDER_PHOTOS = "$FOLDERS/photos"
    /** GET [PhotoAlbumList]; POST [AlbumName] makes one. */
    const val ALBUMS = "$BASE/albums"
    /** PUT [AlbumName] renames; DELETE removes the album (never a file). */
    fun album(id: Long) = "$ALBUMS/$id"
    /** GET [PhotoPage]; POST [AlbumPhotos] adds. */
    fun albumPhotos(id: Long) = "${album(id)}/photos"
    /** DELETE takes the photo out of the album. */
    fun albumPhoto(id: Long, itemId: Long) = "${albumPhotos(id)}/$itemId"
    /** GET [PhotoDetails] of one photo. */
    fun item(itemId: Long) = "$BASE/items/$itemId"
    /** GET the photo's own file: only for a paired device the owner allowed to download originals. */
    fun original(itemId: Long) = "${item(itemId)}/original"
}

/** Where a photo was taken, in decimal degrees (north and east positive). */
@Serializable
data class PhotoLocation(val latitude: Double, val longitude: Double)

/**
 * One photo's details. [location] is given only while the owner has "Show where photos were taken"
 * on; [canDownload] says whether this device may fetch the original file.
 */
@Serializable
data class PhotoDetails(
    val photo: PhotoEntry,
    val location: PhotoLocation? = null,
    val canDownload: Boolean = false,
)

@Serializable
data class PhotoEntry(
    val item: Item,
    /** Local time as the camera wrote it (`2024-03-15T14:22:01`), else the file's modified time. */
    val takenAt: String,
    /** The pixel size as shown, when the file says. */
    val width: Int? = null,
    val height: Int? = null,
)

/** [nextCursor] is null on the last page. */
@Serializable
data class PhotoPage(val photos: List<PhotoEntry>, val nextCursor: String? = null)

/** [month] is `YYYY-MM`. */
@Serializable
data class PhotoMonth(val month: String, val count: Int)

/** Newest first. */
@Serializable
data class PhotoMonths(val months: List<PhotoMonth>)

/**
 * A folder of one library folder. [folder] names it in requests: its path relative to the library
 * folder, with `/` (empty for the library folder itself); in a library of several folders `//<number>`
 * follows, so equal paths stay apart. [name] is what to show.
 */
@Serializable
data class PhotoFolder(val libraryId: Long, val folder: String, val name: String, val count: Int, val coverItemId: Long)

@Serializable
data class PhotoFolderList(val folders: List<PhotoFolder>)

/** An album made on the server; [count] and [coverItemId] (its newest photo) are of what the user sees. */
@Serializable
data class PhotoAlbum(val id: Long, val name: String, val count: Int, val coverItemId: Long? = null)

@Serializable
data class PhotoAlbumList(val albums: List<PhotoAlbum>)

@Serializable
data class AlbumName(val name: String)

@Serializable
data class AlbumPhotos(val itemIds: List<Long>)

// ---- Plugin `songs` (specs/plan-songs-photos.md) --------------------------------------------------

/**
 * Artists, albums, songs, folders and playlists of the songs libraries, from the files' own tags.
 * `library` limits an answer to one library; without it, every songs library the user may see.
 */
object SongsApi {
    const val BASE = "${ApiV1.BASE}/plugins/songs"
    const val DEFAULT_LIMIT = 200
    const val MAX_LIMIT = 1000
    /** The most songs a playlist holds. */
    const val MAX_PLAYLIST = 2000

    /** GET [SongAlbumList], by artist and title; `artist` limits it to one artist's albums. */
    const val ALBUMS = "$BASE/albums"
    /** GET [AlbumSongs]: the album's songs in playing order. */
    fun album(id: String) = "$ALBUMS/$id"
    /** GET [SongArtistList]. */
    const val ARTISTS = "$BASE/artists"
    /** GET [SongPage] by title; `artist`, or `library` with `folder`, narrow it; `offset` and `limit` page it. */
    const val SONGS = "$BASE/songs"
    /** GET [SongEntry]: one song by its item id, with what its tags say. */
    fun song(itemId: Long) = "$SONGS/$itemId"
    /** GET [SongFolderList]. */
    const val FOLDERS = "$BASE/folders"
    /** GET [PlaylistList], the user's own; POST [PlaylistName] makes one. */
    const val PLAYLISTS = "$BASE/playlists"
    /** PUT [PlaylistName] renames; DELETE removes the playlist (never a file). */
    fun playlist(id: Long) = "$PLAYLISTS/$id"
    /** GET [PlaylistSongs]; POST [PlaylistItems] adds at the end; PUT [PlaylistItems] sets the songs and their order. */
    fun playlistSongs(id: Long) = "${playlist(id)}/songs"
    /** DELETE takes the song out of the playlist. */
    fun playlistSong(id: Long, itemId: Long) = "${playlistSongs(id)}/$itemId"
}

/** One song: its [item] (what is played) and what its tags say. */
@Serializable
data class SongEntry(
    val item: Item,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val disc: Int? = null,
    val track: Int? = null,
    val durationMs: Long? = null,
)

/** [coverItemId] is the song whose poster is the album's cover. */
@Serializable
data class SongAlbum(
    val id: String,
    val libraryId: Long,
    val title: String,
    val artist: String? = null,
    val year: Int? = null,
    val count: Int,
    val coverItemId: Long,
)

@Serializable
data class SongAlbumList(val albums: List<SongAlbum>)

@Serializable
data class AlbumSongs(val album: SongAlbum, val songs: List<SongEntry>)

@Serializable
data class SongArtist(val name: String, val albums: Int, val songs: Int, val coverItemId: Long)

@Serializable
data class SongArtistList(val artists: List<SongArtist>)

/** [nextOffset] is null on the last page. */
@Serializable
data class SongPage(val songs: List<SongEntry>, val nextOffset: Int? = null)

/** A folder of one library folder, named in requests by [folder] as [PhotoFolder.folder] is. */
@Serializable
data class SongFolder(val libraryId: Long, val folder: String, val name: String, val count: Int, val coverItemId: Long)

@Serializable
data class SongFolderList(val folders: List<SongFolder>)

/** A playlist of the signed-in user; [count] and [coverItemId] are of what the user sees. */
@Serializable
data class Playlist(val id: Long, val name: String, val count: Int, val coverItemId: Long? = null)

@Serializable
data class PlaylistList(val playlists: List<Playlist>)

@Serializable
data class PlaylistName(val name: String)

@Serializable
data class PlaylistItems(val itemIds: List<Long>)

@Serializable
data class PlaylistSongs(val playlist: Playlist, val songs: List<SongEntry>)

// ---- Plugin `playback-marks` (specs/plan-skip-intro-next.md) -------------------------------------

/** What a marked part of an episode is. */
@Serializable
enum class MarkKind { INTRO, RECAP, CREDITS }

/** Where a mark came from: the file's chapters, a comparison of the season's audio, or the owner. */
@Serializable
enum class MarkSource { CHAPTERS, SEASON, OWNER }

/** A part of an item, in milliseconds from its start; [confidence] is 0 to 1. */
@Serializable
data class PlaybackMark(val kind: MarkKind, val startMs: Long, val endMs: Long, val source: MarkSource, val confidence: Double = 1.0)

/** An item's marks, at most one of each kind. */
@Serializable
data class PlaybackMarks(val itemId: Long, val marks: List<PlaybackMark> = emptyList())

object PlaybackMarksApi {
    const val BASE = "${ApiV1.BASE}/plugins/playback-marks"
    /** GET [PlaybackMarks]. */
    fun item(id: Long) = "$BASE/items/$id"
}

// ---- Plugin `documents` (specs/plan-homehub.md, section 2) -----------------------------------------

/**
 * Search of a Documents library by name and, for TXT, MD, CSV, DOCX and XLSX, by content. `library`
 * limits it to one library; without it, every Documents library the user may see. A document the
 * user may not see is never in an answer (a library they may not see answers "not found"). A
 * document's thumbnail is the core's `GET /items/{id}/image/poster` (a JPEG of its first page, or
 * of its first lines of text); a document without one answers "not found" there.
 */
object DocumentsApi {
    const val BASE = "${ApiV1.BASE}/plugins/documents"
    const val DEFAULT_LIMIT = 50
    const val MAX_LIMIT = 200

    /** The longest query that is used; more is cut off. */
    const val MAX_QUERY = 200

    /** GET [DocumentSearch] for `q`; `library` and `limit` narrow it. A blank `q` finds nothing. */
    const val SEARCH = "$BASE/search"
}

/** A part of a text, as character positions: from [start] up to, not including, [end]. */
@Serializable
data class TextRange(val start: Int, val end: Int)

/**
 * One document that matches. [snippet] is a short piece of its text around the match (null when only
 * its name matches); [highlights] are the matched words in it. [matchedName] and [matchedContent]
 * say what matched.
 */
@Serializable
data class DocumentHit(
    val item: Item,
    val matchedName: Boolean,
    val matchedContent: Boolean,
    val snippet: String? = null,
    val highlights: List<TextRange> = emptyList(),
)

/** The answer to a search: [contentSearch] is false when this server could only search names. */
@Serializable
data class DocumentSearch(val query: String, val hits: List<DocumentHit>, val contentSearch: Boolean = true)
