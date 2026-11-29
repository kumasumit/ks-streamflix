package com.ks.streamflix.client

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.MarkSource
import com.ks.streamflix.api.PlaybackMark
import com.ks.streamflix.client.playback.GuideRun
import com.ks.streamflix.client.playback.GuideStep
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.playback.Prompt
import com.ks.streamflix.client.playback.Viewer
import com.ks.streamflix.client.playback.nextEpisode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayGuideTest {
    private fun episode(id: Long, season: Int, number: Int, series: String = "Show", available: Boolean = true) =
        Item(id, 1, ItemKind.EPISODE, "Episode $number", series = series, season = season, episode = number, size = 1, container = "mkv", available = available)

    private val next = episode(2, 1, 2)
    private val intro = PlaybackMark(MarkKind.INTRO, 30_000, 90_000, MarkSource.CHAPTERS)
    private val credits = PlaybackMark(MarkKind.CREDITS, 500_000, 600_000, MarkSource.CHAPTERS)

    private fun GuideRun.at(position: Long, passed: Long = 0, playing: Boolean = true, controls: Boolean = false) =
        update(position, 600_000, playing, passed, controls)

    @Test fun theNextEpisodeInOrder() {
        val all = listOf(episode(4, 2, 1), episode(2, 1, 2), episode(1, 1, 1), episode(9, 1, 3, series = "Other"), episode(3, 1, 10))
        fun after(id: Long) = nextEpisode(all, all.first { it.id == id })?.id
        assertEquals(2L, after(1))
        assertEquals(3L, after(2))
        assertEquals(4L, after(3), "on to the next season")
        assertNull(after(4), "the last episode has none")
        assertNull(nextEpisode(listOf(episode(1, 1, 1), episode(2, 1, 2, available = false), episode(3, 1, 3)), episode(1, 1, 1)), "nothing is jumped over")
        assertEquals(3L, nextEpisode(listOf(episode(1, 1, 1), episode(2, 1, 1), episode(3, 1, 2)), episode(1, 1, 1))?.id, "not another copy")
        assertNull(nextEpisode(all, Item(7, 1, ItemKind.MOVIE, "Film", size = 1, container = "mp4")))
    }

    @Test fun theSkipButtonShowsDuringTheIntroFadesAndReturns() {
        val run = GuideRun(PlayGuide(listOf(intro)))
        assertNull(run.at(29_000).prompt)
        val skip = run.at(30_000, 1_000).prompt as Prompt.Skip
        assertEquals(MarkKind.INTRO to 90_000L, skip.kind to skip.toMs)
        assertEquals(skip, run.at(37_000, 7_000).prompt)
        assertNull(run.at(38_000, 1_000).prompt, "faded after 8 s unused")
        assertEquals(skip, run.at(39_000, 1_000, controls = true).prompt, "back with the controls")
        run.dismiss(skip)
        assertNull(run.at(40_000, 100, controls = true).prompt, "Back hides it")
        run.controlsShown()
        assertEquals(skip, run.at(40_100, 100, controls = true).prompt)
        assertEquals(90_000L, run.skip(skip))
        assertEquals(Viewer(interacted = true, skippedIntro = true), run.viewer)
        assertNull(run.at(90_000).prompt)
        assertNull(GuideRun(PlayGuide()).at(40_000).prompt, "no marks, no button")
    }

    @Test fun introsAreSkippedByThemselvesOnceWhenAsked() {
        listOf(PlayGuide(listOf(intro), autoSkipIntro = true), PlayGuide(listOf(intro), skipIntroOnce = true)).forEach { guide ->
            val run = GuideRun(guide)
            assertEquals(GuideStep(seekTo = 90_000), run.at(30_100))
            assertTrue(run.viewer.skippedIntro)
            assertFalse(run.viewer.interacted)
            run.at(95_000)
            assertTrue(run.at(31_000).prompt is Prompt.Skip, "going back lets it be watched")
        }
        val recap = PlaybackMark(MarkKind.RECAP, 0, 20_000, MarkSource.OWNER)
        assertTrue(GuideRun(PlayGuide(listOf(recap), autoSkipIntro = true)).at(100).prompt is Prompt.Skip, "a recap is only offered")
    }

    @Test fun theCardCountsDownAtTheCreditsAndPlaysTheNext() {
        val run = GuideRun(PlayGuide(listOf(credits), next))
        assertNull(run.at(499_000).prompt)
        assertEquals(Prompt.Next(next, 10), run.at(500_000).prompt)
        assertEquals(Prompt.Next(next, 7), run.at(503_000, 3_000).prompt)
        assertEquals(Prompt.Next(next, 7), run.at(503_000, 60_000, playing = false).prompt, "a pause holds the countdown")
        assertTrue(run.at(509_900, 6_900).prompt is Prompt.Next)
        assertTrue(run.at(510_000, 100).playNext)
        assertTrue(run.nextAtEnd())
    }

    @Test fun watchCreditsCancelsAndSeekingBackStartsOver() {
        val run = GuideRun(PlayGuide(listOf(credits), next))
        run.dismiss(run.at(500_000).prompt!!)
        assertEquals(GuideStep(), run.at(520_000, 20_000))
        assertFalse(run.nextAtEnd())
        run.at(400_000)
        assertEquals(Prompt.Next(next, 10), run.at(500_000).prompt)
        assertTrue(run.nextAtEnd())
    }

    @Test fun withoutCreditsTheCardShowsTwentySecondsBeforeTheEnd() {
        val run = GuideRun(PlayGuide(next = next))
        assertNull(run.at(579_000).prompt)
        assertTrue(run.at(580_000).prompt is Prompt.Next)
    }

    @Test fun withoutAutoPlayTheCardOnlyOffersAndTheLastEpisodeHasNone() {
        val run = GuideRun(PlayGuide(listOf(credits), next, autoPlayNext = false))
        assertEquals(Prompt.Next(next, null), run.at(590_000, 60_000).prompt)
        assertFalse(run.nextAtEnd())
        val last = GuideRun(PlayGuide(listOf(credits)))
        assertNull(last.at(590_000).prompt)
        assertFalse(last.nextAtEnd())
    }
}
