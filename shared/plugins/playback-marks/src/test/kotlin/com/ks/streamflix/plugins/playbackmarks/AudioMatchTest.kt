package com.ks.streamflix.plugins.playbackmarks

import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.ffmpeg.Ffmpeg
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioMatchTest {
    private fun print(samples: ShortArray) = AudioMatch.fingerprint(TestSound.pcm(samples))

    @Test fun aSharedPartIsFoundWhereverItIs() {
        val intro = TestSound.music(1, 30_000)
        // Not on the 0.1 s grid, and quieter in one of them.
        val a = print(TestSound.join(TestSound.music(2, 12_340), intro, TestSound.music(3, 40_000)))
        val quieter = ShortArray(intro.size) { (intro[it] * 0.6).toInt().toShort() }
        val b = print(TestSound.join(TestSound.music(4, 47_770), quieter, TestSound.music(5, 20_000)))
        val inA = assertNotNull(AudioMatch.shared(a, b))
        assertTrue(abs(inA.startMs - 12_340) <= 1_000 && abs(inA.endMs - 42_340) <= 1_000, "$inA")
        val inB = assertNotNull(AudioMatch.shared(b, a))
        assertTrue(abs(inB.startMs - 47_770) <= 1_000 && abs(inB.endMs - 77_770) <= 1_000, "$inB")
    }

    @Test fun differentShortOrSilentSoundSharesNothing() {
        assertNull(AudioMatch.shared(print(TestSound.music(1, 60_000)), print(TestSound.music(2, 60_000))))
        val short = TestSound.music(3, 10_000)
        assertNull(AudioMatch.shared(print(TestSound.join(TestSound.music(4, 20_000), short)), print(TestSound.join(short, TestSound.music(5, 20_000)))))
        val silence = ShortArray(60 * TestSound.RATE)
        assertNull(AudioMatch.shared(print(silence), print(silence)))
        assertNull(AudioMatch.shared(IntArray(0), print(short)))
    }

    @Test fun thePartMostEpisodesAgreeOnWins() {
        val intro = listOf(AudioMatch.Span(10_000, 40_000), AudioMatch.Span(10_200, 39_800), AudioMatch.Span(9_900, 40_300))
        val other = AudioMatch.Span(100_000, 200_000)
        assertEquals(AudioMatch.Span(10_000, 40_000) to 3, AudioMatch.agreed(intro + other))
        assertNull(AudioMatch.agreed(emptyList()))
    }

    @Test fun chaptersAreKnownByTheirNames() {
        listOf("Intro", "OPENING", "Opening Credits", "Intro 1", "इंट्रो", "शुरुआत").forEach { assertEquals(MarkKind.INTRO, ChapterMarks.kindOf(it), it) }
        listOf("Recap", "Previously on Test Show", "पिछली कड़ी में", "अब तक").forEach { assertEquals(MarkKind.RECAP, ChapterMarks.kindOf(it), it) }
        listOf("End Credits", "Credits", "Ending", "Preview", "क्रेडिट", "समापन").forEach { assertEquals(MarkKind.CREDITS, ChapterMarks.kindOf(it), it) }
        listOf("Chapter 1", "", "The introduction of Sam", "Part 2", "अंतरिक्ष").forEach { assertNull(ChapterMarks.kindOf(it), it) }
    }

    @Test fun chapterMarksStayInTheirHalf() {
        fun chapter(start: Int, end: Int, title: String) = Ffmpeg.Chapter(start * 1000L, end * 1000L, title)
        val marks = ChapterMarks.marks(
            listOf(chapter(0, 60, "Recap"), chapter(60, 150, "Intro"), chapter(150, 1200, "Story"), chapter(1200, 1290, "Credits"), chapter(1290, 1320, "Preview")),
            1_320_000,
        ).associateBy { it.kind }
        assertEquals(60_000L to 150_000L, marks[MarkKind.INTRO]!!.let { it.startMs to it.endMs })
        assertEquals(0L to 60_000L, marks[MarkKind.RECAP]!!.let { it.startMs to it.endMs })
        assertEquals(1_200_000L to 1_320_000L, marks[MarkKind.CREDITS]!!.let { it.startMs to it.endMs })
        assertTrue(ChapterMarks.marks(listOf(chapter(0, 600, "Opening"), chapter(600, 700, "Story")), 700_000).isEmpty(), "ten minutes is no intro")
    }

    @Test fun ownerTimes() {
        assertEquals(58_000L, MarksService.parseTime("0:58"))
        assertEquals(58_000L, MarksService.parseTime(" 58 "))
        assertEquals(3_723_000L, MarksService.parseTime("1:02:03"))
        listOf("", "1:", "a", "1:75", "1:2:3:4", "-1").forEach { assertNull(MarksService.parseTime(it), it) }
        assertEquals("2:28", MarksService.formatTime(148_000))
        assertEquals("1:02:03", MarksService.formatTime(3_723_000))
    }
}
