package com.ks.streamflix.client.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.AudioStream
import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemDetails
import com.ks.streamflix.api.MediaInfo
import com.ks.streamflix.api.SubtitleTrack
import com.ks.streamflix.client.ChosenAudio
import com.ks.streamflix.client.EmbeddedSubtitle
import com.ks.streamflix.client.PlaySubtitle
import com.ks.streamflix.client.qualityLabels
import com.ks.streamflix.client.TrackChoice
import com.ks.streamflix.client.trackNames
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_media_audio
import com.ks.streamflix.client.resources.client_media_subtitles
import com.ks.streamflix.client.resources.client_subtitles_off
import com.ks.streamflix.client.resources.client_tracks_audio
import com.ks.streamflix.client.resources.client_tracks_count
import com.ks.streamflix.client.resources.client_tracks_no_subtitles
import com.ks.streamflix.client.resources.client_tracks_subtitles
import com.ks.streamflix.client.resources.client_tracks_unnamed
import com.ks.streamflix.client.resources.details_attribution_tmdb
import com.ks.streamflix.client.ui.formatTime
import com.ks.streamflix.client.ui.PillShape
import com.ks.streamflix.client.ui.focusRing
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Decoded images, kept to a fixed number so a long library does not fill a low-memory TV.
 * Images are fetched at the size they are shown (the server resizes them). A picture is kept until
 * it is pushed out; "no picture" is kept only for [MISSING_MILLIS] (SF-095: a document's thumbnail
 * that was not there at one moment, or did not decode, stayed a letter until the app was restarted);
 * a load that fails or is cancelled (a card scrolled away) is not kept.
 */
object ImageCache {
    private const val MAX = 60
    internal const val MISSING_MILLIS = 5_000L
    private class Entry(val image: ImageBitmap?, val until: Long)
    private val map = LinkedHashMap<String, Entry>(MAX, 0.75f, true)
    internal var now: () -> Long = { com.ks.streamflix.client.SystemClock.elapsed() }

    suspend fun get(key: String, load: suspend () -> ImageBitmap?): ImageBitmap? {
        synchronized(map) {
            val kept = map[key]
            if (kept != null) {
                if (kept.image != null || now() < kept.until) return kept.image
                map.remove(key)
            }
        }
        val image = load()
        synchronized(map) {
            map[key] = Entry(image, now() + MISSING_MILLIS)
            while (map.size > MAX) map.remove(map.keys.first())
        }
        return image
    }

    internal fun clear() = synchronized(map) { map.clear() }
}

/**
 * Plugin `metadata` (pairs with the server's metadata plugins, `local-metadata` and `tmdb`):
 * posters on the cards, and the plot, genres and rating on an item's page, with TMDB's notice
 * when TMDB supplied anything.
 */
class MetadataPlugin : ClientPlugin {
    override val id = "metadata"

    override fun install(context: ClientPluginContext) {
        context.addCardImage { client, item, width ->
            ImageCache.get("${client.cacheKey}|${item.id}|poster|$width") {
                client.image(item.id, ImageKind.POSTER, width)?.let { runCatching { it.decodeToImageBitmap() }.getOrNull() }
            }
        }
        context.addCardBackdrop { client, item, width ->
            ImageCache.get("${client.cacheKey}|${item.id}|backdrop|$width") {
                client.image(item.id, ImageKind.BACKDROP, width)?.let { runCatching { it.decodeToImageBitmap() }.getOrNull() }
            }
        }
        context.addDetailSection(object : DetailSection {
            var details by mutableStateOf<ItemDetails?>(null)

            override suspend fun load(client: StreamflixClient, item: Item) {
                details = null
                details = runCatching { client.details(item.id) }.getOrNull()
            }

            @Composable
            override fun Content(item: Item) {
                val d = details?.takeIf { it.itemId == item.id } ?: return
                Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val facts = listOfNotNull(d.rating?.let { "★ ${(it * 10).toInt() / 10.0}" }, d.genres.takeIf { it.isNotEmpty() }?.joinToString(", "))
                    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    d.plot?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    if ("tmdb" in d.sources) {
                        Text(stringResource(Res.string.details_attribution_tmdb), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        })
    }
}

/** Plugin `media-info`: one line on an item's page, such as `1:42:10 · 1920×1080 · H264 · 2 audio tracks`. */
class MediaInfoPlugin : ClientPlugin {
    override val id = "media-info"

    override fun install(context: ClientPluginContext) {
        context.addDetailSection(object : DetailSection {
            var info by mutableStateOf<MediaInfo?>(null)

            override suspend fun load(client: StreamflixClient, item: Item) {
                info = null
                info = runCatching { client.mediaInfo(item.id) }.getOrNull()
            }

            @Composable
            override fun Content(item: Item) {
                val m = info?.takeIf { it.itemId == item.id } ?: return
                val parts = buildList {
                    m.durationMs?.let { add(formatTime(it)) }
                    m.video?.let { add("${it.width}×${it.height}"); add(it.codec.uppercase() + if (it.hdr) " HDR" else "") }
                    if (m.audio.isNotEmpty()) add(pluralStringResource(Res.plurals.client_media_audio, m.audio.size, m.audio.size.toString()))
                    if (m.subtitles.isNotEmpty()) add(pluralStringResource(Res.plurals.client_media_subtitles, m.subtitles.size, m.subtitles.size.toString()))
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val quality = qualityLabels(m)
                    if (quality.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            quality.forEach { label ->
                                Surface(shape = PillShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                                    Text(label, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                    if (parts.isNotEmpty()) Text(parts.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        })
    }
}

/**
 * Plugin `subtitles` (pairs with the server plugin): the audio and subtitle choice on a film or
 * episode page, two buttons opening a list each (specs/episode-page.md), which the built-in player
 * then starts with. The viewer's choice is remembered for that item on this device.
 */
class SubtitlesPlugin : ClientPlugin {
    override val id = "subtitles"

    override fun install(context: ClientPluginContext) {
        val lists = context.host.trackLists
        val settings = context.host.settings
        var forItem by mutableStateOf<Long?>(null)
        // The saved server the tracks are from: two servers use the same item IDs.
        var forServer: String? = null
        /** Null until the server has answered, and for a server without subtitles. */
        var tracks by mutableStateOf<List<SubtitleTrack>?>(null)
        var audio by mutableStateOf<List<AudioStream>>(emptyList())
        var chosen by mutableStateOf<String?>(null)
        /** The ffprobe index of the audio the viewer chose; null: left to the player. */
        var chosenAudio by mutableStateOf<Int?>(null)

        context.addDetailSection(object : DetailSection {
            override suspend fun load(client: StreamflixClient, item: Item) {
                if (!com.ks.streamflix.client.ui.hasTracks(item.kind)) { forItem = null; return }
                forItem = item.id
                forServer = client.serverKey
                tracks = null
                audio = emptyList()
                val found = runCatching { client.subtitles(item.id) }.getOrNull()
                val heard = runCatching { client.mediaInfo(item.id) }.getOrNull()?.audio.orEmpty()
                if (forServer != client.serverKey || forItem != item.id) return
                val kept = TrackMemory.read(settings.getString(TrackMemory.key(forServer, item.id)))
                val usual = (found?.firstOrNull { it.default } ?: found?.firstOrNull { it.forced })?.id
                chosen = when {
                    kept.subtitlesOff -> null
                    found?.any { it.id == kept.subtitle } == true -> kept.subtitle
                    else -> usual
                }
                chosenAudio = kept.audio?.takeIf { index -> heard.any { it.index == index } }
                audio = heard
                tracks = found
            }

            @Composable
            override fun Content(item: Item) {
                if (forItem != item.id || !com.ks.streamflix.client.ui.hasTracks(item.kind)) return
                val subtitles = tracks
                if (subtitles == null && audio.isEmpty()) return
                var open by remember(item.id) { mutableStateOf<String?>(null) }
                fun keep(change: (KeptTracks) -> KeptTracks) {
                    val key = TrackMemory.key(forServer, item.id)
                    settings.putString(key, TrackMemory.write(change(TrackMemory.read(settings.getString(key)))))
                }
                val unnamed = stringResource(Res.string.client_tracks_unnamed, "%n%")
                fun choices(pairs: List<Pair<String, String?>>) = pairs.zip(trackNames(pairs.map { it.second to null })) { (id, language), name ->
                    TrackChoice(id, language, name.ifEmpty { unnamed.replace("%n%", (pairs.indexOfFirst { it.first == id } + 1).toString()) })
                }
                val heard = choices(audio.map { it.index.toString() to it.language })
                val heardNow = (chosenAudio ?: audio.firstOrNull { it.default }?.index ?: audio.firstOrNull()?.index)?.toString()
                val read = choices(subtitles.orEmpty().map { it.id to it.language })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (heard.isNotEmpty()) {
                        TrackButton(
                            stringResource(Res.string.client_tracks_audio, heard.firstOrNull { it.id == heardNow }?.name.orEmpty()),
                            pluralStringResource(Res.plurals.client_tracks_count, heard.size, heard.size.toString()),
                        ) { open = "audio" }
                    }
                    if (subtitles != null) {
                        if (read.isEmpty()) TrackButton(stringResource(Res.string.client_tracks_no_subtitles), null, enabled = false) {}
                        else TrackButton(
                            stringResource(Res.string.client_tracks_subtitles, read.firstOrNull { it.id == chosen }?.name ?: stringResource(Res.string.client_subtitles_off)),
                            pluralStringResource(Res.plurals.client_media_subtitles, read.size, read.size.toString()),
                        ) { open = "subtitles" }
                    }
                }
                when (open) {
                    "audio" -> lists.Audio(heard, heardNow, { id ->
                        chosenAudio = id.toInt()
                        keep { it.copy(audio = id.toInt()) }
                        open = null
                    }) { open = null }
                    "subtitles" -> lists.Subtitles(read, chosen, { id ->
                        chosen = id
                        keep { it.copy(subtitle = id, subtitlesOff = id == null) }
                        open = null
                    }) { open = null }
                }
            }
        })
        context.addPlayDecorator { client, item, request ->
            if (forItem != item.id || forServer != client.serverKey) return@addPlayDecorator request.copy(subtitles = emptyList())
            val available = tracks.orEmpty()
            fun asPlay(track: SubtitleTrack) = PlaySubtitle(client.url(track.path), track.language, track.label, embedded = track.id.startsWith(EMBEDDED))
            // The player can switch between the text tracks while watching.
            val all = request.copy(
                subtitles = available.filterNot { it.burnIn }.map(::asPlay),
                audio = audio.indexOfFirst { it.index == chosenAudio }.takeIf { it >= 0 }?.let { ChosenAudio(audio[it].index, it) },
            )
            val track = available.firstOrNull { it.id == chosen } ?: return@addPlayDecorator all
            // A picture track is burned in by the server's transcode plugin; a text track is drawn by the player.
            if (track.burnIn) all.copy(burnSubtitleIndex = track.streamIndex)
            else all.copy(
                subtitle = asPlay(track),
                embeddedSubtitle = available.filter { it.id.startsWith(EMBEDDED) }.sortedBy { it.streamIndex }
                    .indexOfFirst { it.id == track.id }.takeIf { it >= 0 }?.let { EmbeddedSubtitle(it, track.language) },
            )
        }
    }
}

/** How the server names a subtitle track that is inside the file (`stream-<index>`). */
private const val EMBEDDED = "stream-"

/** A page's choice for one item: an audio stream, a subtitle, or subtitles off. */
data class KeptTracks(val audio: Int? = null, val subtitle: String? = null, val subtitlesOff: Boolean = false)

/** How a page's choice is kept in the settings: `audio|subtitle`, with `-` for subtitles off. */
object TrackMemory {
    fun key(server: String?, item: Long) = "tracks.${server.orEmpty()}.$item"

    fun write(kept: KeptTracks) = "${kept.audio ?: ""}|${if (kept.subtitlesOff) "-" else kept.subtitle.orEmpty()}"

    fun read(value: String?): KeptTracks {
        val parts = value?.split('|', limit = 2) ?: return KeptTracks()
        val subtitle = parts.getOrNull(1).orEmpty()
        return KeptTracks(parts[0].toIntOrNull(), subtitle.takeIf { it.isNotEmpty() && it != "-" }, subtitle == "-")
    }
}

/** “Audio: Hindi ▾” with how many there are; without anything to choose it takes no focus. */
@Composable
private fun TrackButton(label: String, count: String?, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.focusRing(PillShape)) {
        Text(label)
        if (count != null) {
            Surface(Modifier.padding(start = 8.dp), shape = PillShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(count, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
