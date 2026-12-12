package com.ks.streamflix.server.domain

import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.LibraryKind

/** What a file's path says about it, before any metadata is read. */
data class ParsedName(
    val kind: ItemKind,
    val title: String,
    val year: Int? = null,
    val series: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

/**
 * Reads titles from file and folder names.
 *
 * Films: `Film Name (2019).mkv`, `Film.Name.2019.1080p.mkv`, or `Film Name (2019)/film.mkv`.
 * Series: `Show/Season 01/Show S01E02 Title.mkv`, `Show/Show 1x02.mkv`, `Show S01E02.mkv`.
 */
object NameParser {
    val videoExtensions = setOf(
        "mkv", "mp4", "m4v", "mov", "avi", "webm", "ts", "m2ts", "mts", "wmv", "mpg", "mpeg", "flv", "ogv", "3gp",
    )

    /** RAW camera files: listed, and shown by the preview inside them (the `photos` plugin). */
    val rawExtensions = setOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf")

    /** The photo formats: Java reads some itself, the bundled FFmpeg the others. */
    val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "bmp", "heic", "heif", "webp") + rawExtensions

    private val yearRegex = Regex("""(?<![0-9])[(\[]?((?:19|20)[0-9]{2})[)\]]?(?![0-9])""")
    // Matches S01E02, S1 - EP03, S2 Finale - EP05, Season 1 Episode 2, etc.
    private val episodeRegex = Regex(
        """(?i)(?<![a-z0-9])(?:s|season[ ._-]+)([0-9]{1,2})(?:[ ._-]+(?:finale|special|part[ ._-]*[0-9]+))?[ ._-]*(?:ep|episode|e)[ ._-]*([0-9]{1,3})(?![0-9])""",
    )
    private val crossRegex = Regex("""(?i)(?<![a-z0-9])([0-9]{1,2})x([0-9]{1,3})(?![0-9])""")
    private val episodeOnlyRegex = Regex("""(?i)(?<![a-z0-9])(?:ep|episode)[ ._-]*([0-9]{1,3})(?![0-9])""")
    private val seasonFolderRegex = Regex("""(?i)^(?:season|series|s)[ ._-]*([0-9]{1,2})$""")

    /** A TMDB id the owner wrote into a file or folder name: `Name [tmdbid-12345]`, `Name {tmdb-12345}`. */
    private val tmdbRegex = Regex("""(?i)[\[{(]\s*tmdb(?:id)?\s*[-=]\s*([0-9]{1,9})\s*[\]})]""")
    private val folderYearRegex = Regex("""[(\[]((?:19|20)[0-9]{2})[)\]]""")

    /** The TMDB id in a path; the part nearest the file wins. */
    fun tmdbId(segments: List<String>): Long? =
        segments.asReversed().firstNotNullOfOrNull { tmdbRegex.find(it)?.groupValues?.get(1)?.toLong() }

    /** The year a series folder names, as in `Love (2020)/Season 01/…`: the folders nearest the file first. */
    fun seriesYear(segments: List<String>): Int? {
        val stem = segments.last().substringBeforeLast('.')
        val before = (episodeRegex.find(stem) ?: crossRegex.find(stem) ?: episodeOnlyRegex.find(stem))?.let { stem.substring(0, it.range.first) }
        val folders = segments.dropLast(1).takeLast(2).asReversed().filterNot { seasonFolderRegex.matches(it.trim()) }
        return (folders + listOfNotNull(before)).firstNotNullOfOrNull { folderYearRegex.find(it)?.groupValues?.get(1)?.toInt() }
    }

    /** Words that start the release details of a name (quality, source, codec); the title ends before them. */
    private val tags = setOf(
        "2160p", "1080p", "1080i", "720p", "576p", "480p", "4k", "uhd", "hdr", "hdr10", "dv",
        "bluray", "blu-ray", "bdrip", "brrip", "webrip", "web-dl", "webdl", "web", "hdtv", "dvdrip", "dvd", "remux",
        "x264", "x265", "h264", "h265", "hevc", "avc", "xvid", "aac", "ac3", "dts", "atmos",
        "proper", "repack", "extended", "unrated", "remastered", "imax",
    )

    /** A title with `S01E02` in it: in a film library, most likely an episode of a series. */
    fun looksLikeEpisode(title: String): Boolean = episodeRegex.containsMatchIn(title)

    fun isVideo(fileName: String): Boolean =
        !fileName.startsWith(".") && fileName.substringAfterLast('.', "").lowercase() in videoExtensions

    /** The phone videos a photo library lists among its pictures. */
    val photoVideoExtensions = setOf("mov", "mp4")

    /** The audio files a songs library lists, beside its music videos. */
    val songExtensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

    /**
     * Whether a file belongs in a library of [kind]: pictures and phone videos in a photo library,
     * songs and music videos in a songs library, videos in the others.
     */
    fun belongs(segments: List<String>, kind: LibraryKind): Boolean {
        val name = segments.last()
        val extension = name.substringAfterLast('.', "").lowercase()
        return when (kind) {
            LibraryKind.MOVIES, LibraryKind.SHOWS -> isVideo(name) && !isExtra(segments)
            LibraryKind.PHOTOS -> !name.startsWith(".") && (extension in imageExtensions || extension in photoVideoExtensions)
            // A music video may be named "… trailer" or sit in "Extras": nothing is skipped.
            LibraryKind.SONGS -> !name.startsWith(".") && (extension in songExtensions || extension in videoExtensions)
            LibraryKind.MUSIC_VIDEOS -> !name.startsWith(".") && extension in videoExtensions
            LibraryKind.DOCUMENTS -> !name.startsWith(".") && !name.equals("thumbs.db", true) && !name.equals("desktop.ini", true)
        }
    }

    /** A sample or trailer next to the real file, skipped by the scanner. */
    fun isExtra(segments: List<String>): Boolean {
        val stem = segments.last().substringBeforeLast('.').lowercase()
        if (segments.dropLast(1).any { it.lowercase() in setOf("sample", "samples", "trailers", "extras") }) return true
        return Regex("""(?:^|[ ._-])(sample|trailer)$""").containsMatchIn(stem)
    }

    /**
     * Parses [segments], the path of a file relative to its library folder (folders first, the file
     * name last), for a library of [kind].
     */
    fun parse(segments: List<String>, kind: LibraryKind): ParsedName {
        require(segments.isNotEmpty())
        return when (kind) {
            LibraryKind.MOVIES -> movie(segments)
            LibraryKind.SHOWS -> episode(segments) ?: unnumberedEpisode(segments)
            // A photo, and a video among photos, keeps its file name.
            LibraryKind.PHOTOS -> {
                val video = segments.last().substringAfterLast('.', "").lowercase() in photoVideoExtensions
                ParsedName(if (video) ItemKind.VIDEO else ItemKind.PHOTO, segments.last().substringBeforeLast('.'), null)
            }
            // The file name; the `songs` plugin shows what the file's tags say.
            LibraryKind.SONGS -> {
                val audio = segments.last().substringAfterLast('.', "").lowercase() in songExtensions
                ParsedName(if (audio) ItemKind.SONG else ItemKind.MUSIC_VIDEO, segments.last().substringBeforeLast('.'), null)
            }
            LibraryKind.MUSIC_VIDEOS -> ParsedName(ItemKind.MUSIC_VIDEO, segments.last().substringBeforeLast('.'), null)
            LibraryKind.DOCUMENTS -> {
                val name = segments.last()
                val stem = name.substringBeforeLast('.').ifEmpty { name }
                ParsedName(ItemKind.DOCUMENT, stem, null)
            }
        }
    }

    private fun movie(segments: List<String>): ParsedName {
        val stem = segments.last().substringBeforeLast('.')
        val fromFile = titleAndYear(stem)
        if (fromFile.second != null || segments.size == 1) return ParsedName(ItemKind.MOVIE, fromFile.first, fromFile.second)
        // `Film Name (2019)/film.mkv`: the folder has the better name.
        val fromFolder = titleAndYear(segments[segments.size - 2])
        return if (fromFolder.second != null) ParsedName(ItemKind.MOVIE, fromFolder.first, fromFolder.second)
        else ParsedName(ItemKind.MOVIE, fromFile.first, null)
    }

    private fun episode(segments: List<String>): ParsedName? {
        val stem = segments.last().substringBeforeLast('.')
        val parents = segments.dropLast(1)
        val folders = parents.filterNot { seasonFolderRegex.matches(it.trim()) }
        val seasonFolder = parents.asReversed().firstNotNullOfOrNull { seasonFolderRegex.matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
        val pair = episodeRegex.find(stem) ?: crossRegex.find(stem)
        val match = pair ?: episodeOnlyRegex.find(stem) ?: return null
        val season = if (pair != null) pair.groupValues[1].toInt() else seasonFolder
        val episode = if (pair != null) pair.groupValues[2].toInt() else match.groupValues[1].toInt()
        val before = clean(stem.substring(0, match.range.first))
        val after = cutAtTags(clean(stem.substring(match.range.last + 1)), title = false)
        val series = folders.firstOrNull()?.let { titleAndYear(it).first }?.takeIf { it.isNotEmpty() }
            ?: before.let(::cutAtTags).takeIf { it.isNotEmpty() }
            ?: stem
        val title = after.ifEmpty {
            if (season != null) "$series S%02dE%02d".format(season, episode) else "$series E%02d".format(episode)
        }
        return ParsedName(ItemKind.EPISODE, title, null, series, season, episode)
    }

    /** A video in a series library with no episode number still belongs to its series folder when inside one. */
    private fun unnumberedEpisode(segments: List<String>): ParsedName {
        val base = movie(segments)
        val parents = segments.dropLast(1)
        val season = parents.asReversed().firstNotNullOfOrNull { seasonFolderRegex.matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
        val series = parents.firstOrNull { !seasonFolderRegex.matches(it.trim()) }?.let { titleAndYear(it).first }?.takeIf { it.isNotEmpty() }
        return base.copy(kind = ItemKind.EPISODE, series = series, season = season)
    }

    /** The title and year in a name such as `Film.Name.2019.1080p` or `Film Name (2019)`. */
    private fun titleAndYear(name: String): Pair<String, Int?> {
        val text = clean(name)
        // The last year-like number is the year, so `2001 A Space Odyssey (1968)` keeps its title.
        val match = yearRegex.findAll(text).lastOrNull { it.range.first > 0 }
        if (match != null) {
            val title = cutAtTags(text.substring(0, match.range.first).trim(' ', '-', '(', '['))
            if (title.isNotEmpty()) return title to match.groupValues[1].toInt()
        }
        return cutAtTags(text).ifEmpty { text } to null
    }

    /** Dots and underscores become spaces when the name has no spaces of its own. */
    private fun clean(raw: String): String {
        // The id is for the details plugin; it is no part of the title.
        val name = tmdbRegex.replace(raw, "").trim()
        val spaced = if (' ' !in name) name.replace('.', ' ').replace('_', ' ') else name.replace('_', ' ')
        return spaced.replace(Regex("""\s+"""), " ").trim(' ', '-', '.')
    }

    /**
     * The text before the first release tag. A film or series title never starts with release
     * details, so its first word ("DTS", "4K") is kept ([title]); after an episode number it is not.
     */
    private fun cutAtTags(text: String, title: Boolean = true): String {
        val words = text.split(' ')
        val end = words.withIndex().indexOfFirst { (i, w) -> (i > 0 || !title) && w.lowercase().trim('[', ']', '(', ')') in tags }
        val kept = if (end < 0) words else words.take(end)
        return kept.joinToString(" ").trim(' ', '-', '(', '[')
    }
}
