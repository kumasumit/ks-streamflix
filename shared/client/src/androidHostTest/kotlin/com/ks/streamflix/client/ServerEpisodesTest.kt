package com.ks.streamflix.client

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.utility.playbackengine.player.Track
import com.ks.utility.playbackui.SoundMode
import com.ks.utility.playbackui.SoundSettings
import com.ks.utility.playbackui.testkit.marksProblems
import com.ks.utility.playbackui.testkit.navigatorProblems
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

/** What the server's data looks like to ks-utility's player screen, checked with its own test kit. */
class ServerEpisodesTest {
    private fun episode(n: Int) = Item(n.toLong(), 1, ItemKind.EPISODE, "Episode $n", series = "Show", season = 1, episode = n, size = 1, container = "mp4")

    private fun request(n: Int, of: Int = 3, guide: PlayGuide? = null) = PlayRequest(
        "https://server/items/$n", emptyMap(), "Episode $n", 0, item = episode(n),
        episodes = (1..of).map(::episode), guide = guide,
        subtitles = listOf(PlaySubtitle("https://server/subtitles/$n.vtt", "eng", "English")),
    )

    private val marks = listOf(
        PlaybackMark(MarkKind.INTRO, 10_000, 40_000, MarkSource.CHAPTERS),
        PlaybackMark(MarkKind.CREDITS, 500_000, 600_000, MarkSource.SEASON),
    )

    @Test fun theEpisodeListKeepsTheKitsRules() = runTest {
        val episodes = ServerEpisodes()
        // As the app does: asked for a neighbour, it comes back with that episode's request.
        lateinit var navigator: com.ks.utility.playbackui.EpisodeNavigator
        navigator = episodes.navigator { to -> episodes.show(request(to.id.toInt())) }
        episodes.show(request(2))
        assertEquals(emptyList(), navigatorProblems(navigator))
    }

    @Test fun aSongHasItsQueueEvenAloneAndRepeatOneHoldsIt() {
        val song = Item(7, 1, ItemKind.SONG, "Dawn", size = 1, container = "mp3")
        val request = PlayRequest("https://server/7", emptyMap(), "Dawn", 0, item = song, episodes = listOf(song), songs = mapOf(7L to SongInfo("Asha", "Morning")))
        val shown = episodesOf(request, { null })!!.current!!
        assertEquals("Asha" to "Morning", shown.song?.artist to shown.song?.album)
        val episodes = ServerEpisodes().apply { show(request) }
        assertEquals(true, episodes.settings().playNextAutomatically)
        episodes.repeatOne = true
        assertEquals(false, episodes.settings().playNextAutomatically)
    }

    @Test fun theFirstAndLastEpisodesHaveOneNeighbourAndAFilmNone() {
        assertNull(episodesOf(request(1), { null })!!.previous)
        assertNull(episodesOf(request(3), { null })!!.next)
        assertNull(episodesOf(PlayRequest("https://server/film", emptyMap(), "Film", 0, item = Item(9, 1, ItemKind.MOVIE, "Film", size = 1, container = "mkv")), { null }))
    }

    @Test fun marksAndSubtitlesAreThoseOfTheVideoPlaying() = runTest {
        val episodes = ServerEpisodes()
        episodes.show(request(2, guide = PlayGuide(marks, autoSkipIntro = true, autoPlayNext = false)))
        assertEquals(emptyList(), marksProblems(episodes.marks, "2", 600_000))
        assertEquals(emptyList(), episodes.marks.marks("3").first())
        assertEquals(listOf("https://server/subtitles/2.vtt"), episodes.subtitles("2").first().map { it.uri })
        assertTrue(episodes.settings().skipAutomatically)
        assertFalse(episodes.settings().playNextAutomatically)
    }

    @Test fun tracksOfALanguageCarryOverHoweverTheFileTitlesThem() {
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        val first = com.ks.utility.playbackengine.player.PlaybackState(
            subtitleTracks = listOf(Track(1, "SiteName", "eng"), Track(2, "SiteName", "hin"), Track(3, "Other", "hin")), subtitleTrackId = 3,
        )
        val next = com.ks.utility.playbackengine.player.PlaybackState(subtitleTracks = listOf(Track(7, null, "hin"), Track(8, "x", "eng"), Track(9, null, "hin")))
        assertEquals(9, chosenTracks(first).subtitleIn(next))
    }

    // issue: SF-007
    @Test fun aSubtitleInsideTheFileIsListedOnce() = runTest {
        val subtitles = listOf(PlaySubtitle("https://server/in.vtt", "eng", "English", embedded = true), PlaySubtitle("https://server/beside.vtt", "hin", "Hindi"))
        val episodes = ServerEpisodes()
        episodes.show(request(2).copy(subtitles = subtitles))
        assertEquals(listOf("https://server/beside.vtt"), episodes.subtitles("2").first().map { it.uri })
        // A conversion carries none of the file's own tracks.
        episodes.show(request(2).copy(subtitles = subtitles, hls = true))
        assertEquals(2, episodes.subtitles("2").first().size)
    }

    // issue: SF-006
    @Test fun aSubtitleChosenInsideTheFileIsFoundByPlaceAndLanguage() {
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        val tracks = listOf(Track(4, null, "eng"), Track(5, null, "hin"), Track(6))
        assertEquals(5, EmbeddedSubtitle(1, "hin").trackIn(tracks))
        assertEquals(6, EmbeddedSubtitle(2, "tam").trackIn(tracks))
        assertNull(EmbeddedSubtitle(0, "hin").trackIn(tracks))
        assertNull(EmbeddedSubtitle(3, "hin").trackIn(tracks))
    }

    // issue: SF-004
    @Test fun theChosenAudioAndSubtitleCarryOverByName() {
        val first = com.ks.utility.playbackengine.player.PlaybackState(
            audioTracks = listOf(Track(1, "Hindi"), Track(2, "English")), audioTrackId = 2,
            subtitleTracks = listOf(Track(3, "Hindi 1"), Track(4, "Hindi 2")), subtitleTrackId = 4,
        )
        val next = com.ks.utility.playbackengine.player.PlaybackState(
            audioTracks = listOf(Track(10, "Hindi"), Track(11, "English")), audioTrackId = 10,
            subtitleTracks = listOf(Track(12, "English"), Track(13, "Hindi 2")),
        )
        assertEquals(11, chosenTracks(first).audioIn(next))
        assertEquals(13, chosenTracks(first).subtitleIn(next))
        assertNull(chosenTracks(first.copy(subtitleTrackId = null)).subtitleIn(next))
    }

    @Test fun theSoundChoicesAreKeptAndAnEarlierBuildsChoiceCarriesOver() {
        val settings = object : SettingsStore {
            val values = mutableMapOf<String, String?>()
            override fun getString(key: String) = values[key]
            override fun putString(key: String, value: String?) { values[key] = value }
        }
        val sound = KeptSound(settings)
        val untouched = SoundSettings(video = SoundMode.Original, music = SoundMode.Original)
        assertEquals(untouched, sound.load())
        val chosen = SoundSettings(SoundMode.Custom, SoundMode.Music, bass = 3, dialogue = 7, equalizer = listOf(-12, 0, 12))
        sound.save(chosen)
        assertEquals(chosen, sound.load())
        settings.values["playerSound"] = "Loud"
        assertEquals(untouched.copy(video = SoundMode.LoudClear), sound.load())
    }

    @Test fun anEpisodeLeftInItsCreditsCountsAsWatched() {
        val playing = PlaybackState(positionMs = 0, durationMs = 600_000)
        val marked = request(2, guide = PlayGuide(marks))
        assertFalse(marked.watched(400_000, playing))
        assertTrue(marked.watched(500_000, playing))
        // Without a credits mark, only close to the end.
        assertFalse(request(2).watched(570_000, playing))
        assertTrue(request(2).watched(585_000, playing))
        assertTrue(request(2).watched(0, playing.copy(ended = true)))
    }
}
