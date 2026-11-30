package com.ks.streamflix.client.playback

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.MarkKind
import com.ks.streamflix.api.PlaybackMark

/** The Next episode card counts down this long. */
const val NEXT_COUNTDOWN_MS = 10_000L
/** Without a credits mark the card shows this long before the end. */
const val NEXT_BEFORE_END_MS = 20_000L
/** An unused Skip button fades after this long. */
const val SKIP_FADE_MS = 8_000L
/** After this many episodes in a row without input, the next one asks before it plays. */
const val STILL_WATCHING_AFTER = 3
/** A part this close to its end is not worth a button. */
private const val SKIP_MARGIN_MS = 500L

/**
 * What a player needs for the Skip buttons and Next episode (specs/plan-skip-intro-next.md): the
 * episode's marks, the episode after it, and what the viewer chose.
 */
data class PlayGuide(
    val marks: List<PlaybackMark> = emptyList(),
    val next: Item? = null,
    val autoSkipIntro: Boolean = false,
    val autoPlayNext: Boolean = true,
    /** The viewer skipped the previous episode's intro: this one's is skipped too. */
    val skipIntroOnce: Boolean = false,
    /** The player waits at the start and asks "Are you still watching?". */
    val askStillWatching: Boolean = false,
)

/** What the viewer did while an episode played, for the one after it. */
data class Viewer(val interacted: Boolean, val skippedIntro: Boolean)

/** The button or card on screen. */
sealed interface Prompt {
    /** Skip intro or Skip recap: to [toMs]. */
    data class Skip(val kind: MarkKind, val toMs: Long) : Prompt

    /** The next episode; [secondsLeft] counts down, null when it does not play by itself. */
    data class Next(val item: Item, val secondsLeft: Int?) : Prompt
}

/** What the player does now: show [prompt], jump to [seekTo], or go on to the next episode ([playNext]). */
data class GuideStep(val prompt: Prompt? = null, val seekTo: Long? = null, val playNext: Boolean = false)

/**
 * The episode after [current] in its series: by season and episode number, else by title. Null for
 * the last one, for anything but an episode, and when the next one cannot be played now (nothing is
 * jumped over).
 */
fun nextEpisode(items: List<Item>, current: Item): Item? = neighbour(items, current, step = 1)

/** The episode before [current], by the same rules as [nextEpisode]. */
fun previousEpisode(items: List<Item>, current: Item): Item? = neighbour(items, current, step = -1)

/**
 * [current] with the episodes before and after it that follow on without a gap, in order (by the
 * rules of [nextEpisode]: it ends where the next one cannot be played). Alone for a film.
 */
fun episodeRun(items: List<Item>, current: Item): List<Item> {
    val before = generateSequence(previousEpisode(items, current)) { previousEpisode(items, it) }.toList()
    val after = generateSequence(nextEpisode(items, current)) { nextEpisode(items, it) }.toList()
    return before.asReversed() + current + after
}

private fun neighbour(items: List<Item>, current: Item, step: Int): Item? {
    if (current.kind != ItemKind.EPISODE) return null
    val series = current.series ?: return null
    val order = compareBy<Item>({ it.season ?: 0 }, { it.episode ?: 0 }, { it.title }, { it.id })
    val sorted = items.filter { it.kind == ItemKind.EPISODE && it.libraryId == current.libraryId && it.series == series }.sortedWith(order)
    val episodes = if (step > 0) sorted else sorted.asReversed()
    // Another copy of the same numbered episode is not the next one.
    val found = episodes.dropWhile { it.id != current.id }.drop(1)
        .firstOrNull { current.episode == null || it.episode != current.episode || it.season != current.season }
    return found?.takeIf { it.available }
}

/**
 * One episode's guide while it plays. The player calls [update] a few times a second and after
 * anything the viewer does; everything here is plain state, so it is the same on every client.
 */
class GuideRun(val guide: PlayGuide) {
    /** A remote, touch or key input happened. */
    var interacted = false
    private var skippedIntro = false

    private var segment: PlaybackMark? = null
    private var shownMs = 0L
    private var dismissed = false
    private val skippedByItself = mutableSetOf<MarkKind>()
    private var countdownMs = NEXT_COUNTDOWN_MS
    private var cancelled = false

    val viewer: Viewer get() = Viewer(interacted, skippedIntro)

    private fun creditsFrom(durationMs: Long): Long =
        guide.marks.firstOrNull { it.kind == MarkKind.CREDITS }?.startMs?.takeIf { it < durationMs }
            ?: maxOf(durationMs - NEXT_BEFORE_END_MS, durationMs / 2)

    /**
     * [passedMs] is the time since the last call; [playing] false holds the countdown (paused, or a
     * list open); [controlsVisible] brings a faded Skip button back.
     */
    fun update(positionMs: Long, durationMs: Long, playing: Boolean, passedMs: Long, controlsVisible: Boolean): GuideStep {
        val part = guide.marks.firstOrNull {
            it.kind != MarkKind.CREDITS && positionMs >= it.startMs && positionMs < it.endMs - SKIP_MARGIN_MS
        }
        if (part != segment) {
            segment = part
            shownMs = 0
            dismissed = false
        } else if (part != null) {
            shownMs += passedMs
        }

        val next = guide.next
        if (next != null && durationMs > 0) {
            if (positionMs >= creditsFrom(durationMs)) {
                if (!cancelled) {
                    if (guide.autoPlayNext && playing) countdownMs -= passedMs
                    if (guide.autoPlayNext && countdownMs <= 0) return GuideStep(playNext = true)
                    val seconds = if (guide.autoPlayNext) ((countdownMs + 999) / 1000).toInt() else null
                    return GuideStep(Prompt.Next(next, seconds))
                }
            } else {
                // Back before the credits: the card starts over.
                cancelled = false
                countdownMs = NEXT_COUNTDOWN_MS
            }
        }

        if (part == null) return GuideStep()
        val byItself = part.kind == MarkKind.INTRO && (guide.autoSkipIntro || guide.skipIntroOnce)
        if (byItself && skippedByItself.add(part.kind)) {
            // Once: going back into the intro lets it be watched.
            skippedIntro = true
            return GuideStep(seekTo = part.endMs)
        }
        val show = !dismissed && (shownMs < SKIP_FADE_MS || controlsVisible)
        return GuideStep(if (show) Prompt.Skip(part.kind, part.endMs) else null)
    }

    /** The viewer pressed the Skip button: where to jump to. */
    fun skip(prompt: Prompt.Skip): Long {
        interacted = true
        if (prompt.kind == MarkKind.INTRO) skippedIntro = true
        return prompt.toMs
    }

    /** Back on a prompt: hides the Skip button until the controls are shown again; on the card, "Watch credits". */
    fun dismiss(prompt: Prompt) {
        interacted = true
        when (prompt) {
            is Prompt.Skip -> dismissed = true
            is Prompt.Next -> cancelled = true
        }
    }

    /** The viewer brought up the controls: a hidden Skip button returns with them. */
    fun controlsShown() {
        dismissed = false
    }

    /** Whether the episode's end leads on to the next one. */
    fun nextAtEnd(): Boolean = guide.next != null && guide.autoPlayNext && !cancelled
}
