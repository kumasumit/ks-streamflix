package com.ks.streamflix.plugins.songs

import java.nio.file.Path

/** One song of a library: its file and what it says. */
data class Song(val file: Path, val facts: SongFacts)

/** An album and its songs in playing order; [artist] is null when no song names one. */
data class Album(val title: String, val artist: String?, val year: Int?, val songs: List<Song>)

/**
 * [songs] as albums, by artist and then title. Songs with an album tag belong together when the
 * album's artist and name agree (letter case aside); songs without one form an album per folder,
 * named after it. In an album: disc, then track, then file name; a song without a number comes last.
 */
fun albumsOf(songs: List<Song>): List<Album> = songs
    .groupBy { song ->
        val album = song.facts.album
        if (album == null) listOf("folder", song.file.parent?.toString().orEmpty())
        else listOf("tag", song.facts.albumArtist.orEmpty().lowercase(), album.lowercase())
    }
    .values
    .map { group ->
        val ordered = group.sortedWith(
            compareBy<Song> { it.facts.disc ?: 1 }.thenBy { it.facts.track ?: Int.MAX_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.file.fileName.toString() },
        )
        val first = ordered.first()
        Album(
            // As most of its songs write it.
            title = ordered.mapNotNull { it.facts.album }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?: first.file.parent?.fileName?.toString().orEmpty(),
            artist = ordered.firstNotNullOfOrNull { it.facts.albumArtist },
            year = ordered.firstNotNullOfOrNull { it.facts.year },
            songs = ordered,
        )
    }
    .sortedWith(compareBy<Album, String>(String.CASE_INSENSITIVE_ORDER) { it.artist.orEmpty() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
