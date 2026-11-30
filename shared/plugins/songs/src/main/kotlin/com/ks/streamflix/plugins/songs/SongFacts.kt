package com.ks.streamflix.plugins.songs

import com.ks.streamflix.api.ApiV1
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path

/** The files a Songs library holds. */
val SONG_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

/** What a music file says about itself: its own tags only, never an online lookup (SP7). */
data class SongFacts(
    val title: String,
    val artist: String?,
    /** The artist the album is filed under: its own tag, else the song's artist. */
    val albumArtist: String?,
    val album: String?,
    val disc: Int?,
    val track: Int?,
    val year: Int?,
    val durationMs: Long?,
    /** The file carries a cover picture. */
    val hasCover: Boolean,
)

/**
 * [file]'s facts from ffprobe's JSON. Tag names differ by format (ID3, Vorbis comments, MP4) and
 * in case; Ogg and Opus put them on the audio stream. Without a title tag the file's name is the
 * title, a leading track number taken from it.
 */
fun songFacts(file: Path, probeJson: String?): SongFacts {
    val root = probeJson?.let { runCatching { ApiV1.json.parseToJsonElement(it).jsonObject }.getOrNull() }
    val format = root?.get("format") as? JsonObject
    val streams = (root?.get("streams") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    val tags = buildMap {
        // The container's tags win over a stream's.
        (streams.filter { it.text("codec_type") == "audio" } + listOfNotNull(format)).forEach { owner ->
            (owner["tags"] as? JsonObject)?.forEach { (name, value) ->
                (value as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put(name.lowercase().replace("_", "").replace(" ", ""), it) }
            }
        }
    }
    fun tag(vararg names: String) = names.firstNotNullOfOrNull { tags[it] }
    val name = file.fileName.toString().substringBeforeLast('.')
    val numbered = Regex("""^(\d{1,3})\s*[-._ ]\s*(.+)$""").find(name)
    val artist = tag("artist")
    return SongFacts(
        title = tag("title") ?: numbered?.groupValues?.get(2) ?: name,
        artist = artist,
        albumArtist = tag("albumartist") ?: artist,
        album = tag("album"),
        disc = leadingNumber(tag("disc", "discnumber")),
        track = leadingNumber(tag("track", "tracknumber")) ?: numbered?.groupValues?.get(1)?.toIntOrNull(),
        year = tag("date", "year", "originaldate")?.let { Regex("""\d{4}""").find(it)?.value?.toInt() },
        durationMs = format?.text("duration")?.toDoubleOrNull()?.let { (it * 1000).toLong() },
        hasCover = streams.any { (it["disposition"] as? JsonObject)?.let { d -> (d["attached_pic"] as? JsonPrimitive)?.intOrNull } == 1 },
    )
}

/** "3" and "3/12" are both three. */
private fun leadingNumber(value: String?) = value?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
