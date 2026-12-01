package com.ks.streamflix.client

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.MarkKind as ServerMark
import com.ks.utility.playbackui.EpisodeItem
import com.ks.utility.playbackui.EpisodeList
import com.ks.utility.playbackui.EpisodeNavigator
import com.ks.utility.playbackui.EpisodeSettings
import com.ks.utility.playbackui.ExternalSubtitle as OutsideSubtitle
import com.ks.utility.playbackui.MarkKind
import com.ks.utility.playbackui.PlaybackMark
import com.ks.utility.playbackui.PlaybackMarks
import com.ks.utility.playbackui.SongDetails
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/** Without a credits mark an episode left this close to its end counts as watched. */
private const val WATCHED_TAIL_MS = 20_000L

/**
 * What the server says about the video playing, in the shared player screen's terms: the episodes
 * around it, its intro, recap and credits marks, its subtitle files and the viewer's choices.
 */
class ServerEpisodes {
    var request: PlayRequest? = null
        private set
    /** The line under an episode's title ("Season 1, episode 2"). */
    var detail: (Item) -> String? = { null }

    private val current = MutableStateFlow<PlayRequest?>(null)
    private val list = MutableStateFlow<EpisodeList?>(null)

    /** The name the screen knows the video playing by: the episode's, else its address. */
    val currentId: String? get() = list.value?.current?.id ?: request?.url

    /** The song playing is asked to be repeated: the list does not move on by itself. */
    var repeatOne = false

    fun show(request: PlayRequest) {
        this.request = request
        current.value = request
        list.value = episodesOf(request, detail)
    }

    /** [play] is asked for the episode before or after the one playing. */
    fun navigator(play: (Item) -> Unit): EpisodeNavigator = object : EpisodeNavigator {
        override val episodes: StateFlow<EpisodeList?> = list
        override fun play(id: String) {
            val now = request ?: return
            now.episodes.firstOrNull { it.id.toString() == id && it.id != now.item?.id }?.let(play)
        }
    }

    val marks: PlaybackMarks = PlaybackMarks { id: String ->
        val found: Flow<PlayRequest> = current.filterNotNull()
        found.map { request -> if (request.item?.id?.toString() == id || request.url == id) marksOf(request) else emptyList() }
    }

    fun subtitles(id: String): Flow<List<OutsideSubtitle>> = current.filterNotNull().map { request ->
        if (request.item?.id?.toString() != id && request.url != id) emptyList()
        // Played directly, the player already lists what is inside the file; a conversion has only the server's copies.
        else request.subtitles.filter { request.hls || !it.embedded }.map { OutsideSubtitle(it.url, it.language, it.label.takeIf { _ -> it.language == null }) }
    }

    fun settings() = EpisodeSettings(
        skipAutomatically = request?.guide?.autoSkipIntro ?: false,
        playNextAutomatically = if (request?.item?.isSong == true) !repeatOne else request?.guide?.autoPlayNext ?: true,
    )
}

/**
 * The episodes around the one playing, or the queue of the song playing; null for anything but a
 * song, or an episode with another beside it.
 */
fun episodesOf(request: PlayRequest, detail: (Item) -> String?): EpisodeList? {
    val at = request.episodes.indexOfFirst { it.id == request.item?.id }
    if (at < 0 || (request.episodes.size < 2 && request.item?.isSong != true)) return null
    return EpisodeList(
        request.episodes.map { item ->
            if (!item.isSong) return@map EpisodeItem(item.id.toString(), item.title, detail(item))
            val info = request.songs[item.id]
            EpisodeItem(item.id.toString(), item.title, info?.artist, song = SongDetails(info?.artist, info?.album))
        },
        at,
    )
}

/** The server's marks of the video (phase 2, train A); none without them. */
fun marksOf(request: PlayRequest): List<PlaybackMark> = request.guide?.marks.orEmpty().map { mark ->
    val kind = when (mark.kind) {
        ServerMark.INTRO -> MarkKind.Intro
        ServerMark.RECAP -> MarkKind.Recap
        ServerMark.CREDITS -> MarkKind.Credits
    }
    PlaybackMark(kind, mark.startMs, mark.endMs)
}

/** Whether a video left at [positionMs] has been watched: it ended, or its credits were reached. */
fun PlayRequest.watched(positionMs: Long, state: PlaybackState): Boolean {
    if (state.ended) return true
    if (state.durationMs <= 0) return false
    val credits = guide?.marks?.firstOrNull { it.kind == ServerMark.CREDITS }?.startMs ?: (state.durationMs - WATCHED_TAIL_MS)
    return positionMs >= credits
}
