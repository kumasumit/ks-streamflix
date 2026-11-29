package com.ks.streamflix.plugins.playbackmarks

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Our own small audio fingerprint, and the search for a part two fingerprints share
 * (specs/plan-skip-intro-next.md). Every 0.1 s gives 32 bits: how the sound energy of neighbouring
 * frequency bands changed against a moment before. The same sound gives nearly the same bits, however
 * it was encoded; other sound agrees in about half of them.
 */
internal object AudioMatch {
    const val SAMPLE_RATE = 8_000
    /** One value each 0.1 s. */
    private const val HOP = SAMPLE_RATE / 10
    private const val WINDOW = 4_096
    const val FRAME_MS = 100L
    /** A value stands for the middle of its window. */
    private const val CENTRE_MS = WINDOW * 1000L / SAMPLE_RATE / 2
    /** Each value is compared with the one this many frames before. */
    private const val BEFORE = 3
    private const val BANDS = 33
    /** Quieter than this (mean square of 16-bit samples, about -60 dB) is silence and matches nothing. */
    private const val SILENCE = 1_000.0

    /** Bits that differ, of 32: the same sound stays below, other sound is near 16. */
    private const val SAME_BITS = 10.0
    /** The mean is taken over this many frames. */
    private const val SMOOTH = 20
    /** A shared part is at least 15 s long. */
    private const val MIN_FRAMES = 150

    /** 16-bit little-endian mono samples at [SAMPLE_RATE] to one value per 0.1 s; 0 is silence. */
    fun fingerprint(pcm: ByteArray): IntArray {
        val samples = pcm.size / 2
        if (samples < WINDOW) return IntArray(0)
        val frames = (samples - WINDOW) / HOP + 1
        val window = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2 * PI * it / (WINDOW - 1)) }
        // Band edges as FFT bins, evenly spaced on a logarithmic scale from 300 to 3000 Hz.
        val edges = IntArray(BANDS + 1) { (exp(ln(300.0) + (ln(3000.0) - ln(300.0)) * it / BANDS) * WINDOW / SAMPLE_RATE).roundToInt() }
        val energies = Array(frames) { DoubleArray(BANDS) }
        val loud = BooleanArray(frames)
        val re = DoubleArray(WINDOW)
        val im = DoubleArray(WINDOW)
        for (f in 0 until frames) {
            var square = 0.0
            for (i in 0 until WINDOW) {
                val at = (f * HOP + i) * 2
                val s = ((pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 0xFF)).toDouble()
                square += s * s
                re[i] = s * window[i]
                im[i] = 0.0
            }
            loud[f] = square / WINDOW >= SILENCE
            if (!loud[f]) continue
            fft(re, im)
            for (b in 0 until BANDS) {
                var sum = 0.0
                for (k in edges[b] until maxOf(edges[b + 1], edges[b] + 1)) sum += re[k] * re[k] + im[k] * im[k]
                energies[f][b] = sum
            }
        }
        return IntArray(frames) { f ->
            if (f < BEFORE || !loud[f]) return@IntArray 0
            var bits = 0
            for (b in 0 until 32) {
                val now = energies[f][b] - energies[f][b + 1]
                val then = energies[f - BEFORE][b] - energies[f - BEFORE][b + 1]
                if (now > then) bits = bits or (1 shl b)
            }
            bits
        }
    }

    /** A part of one fingerprint, as times from the start of the decoded audio. */
    data class Span(val startMs: Long, val endMs: Long) {
        val length: Long get() = endMs - startMs
    }

    /**
     * The longest part of [a] that [b] has too, at least 15 s long, whatever its place in [b];
     * null when there is none.
     */
    fun shared(a: IntArray, b: IntArray): Span? {
        var bestFrom = 0
        var bestLength = 0
        val differ = IntArray(a.size + 1)
        // Every way of laying b against a: a[i] beside b[i + shift].
        for (shift in -(a.size - MIN_FRAMES)..(b.size - MIN_FRAMES)) {
            val from = maxOf(0, -shift)
            val to = minOf(a.size, b.size - shift)
            val n = to - from
            if (n < MIN_FRAMES || n <= bestLength) continue
            // Running totals of the differing bits.
            for (i in 0 until n) {
                val x = a[from + i]
                val y = b[from + i + shift]
                differ[i + 1] = differ[i] + if (x == 0 || y == 0) 16 else Integer.bitCount(x xor y)
            }
            var start = -1
            for (i in 0..n) {
                val low = maxOf(0, i - SMOOTH / 2)
                val high = minOf(n, i + SMOOTH / 2)
                val same = i < n && differ[high] - differ[low] <= SAME_BITS * (high - low)
                if (same && start < 0) start = i
                if (!same && start >= 0) {
                    if (i - start > bestLength) {
                        bestLength = i - start
                        bestFrom = from + start
                    }
                    start = -1
                }
            }
        }
        if (bestLength < MIN_FRAMES) return null
        // A part reaching the first or last value reaches that end of the audio.
        val startMs = if (bestFrom <= BEFORE + 1) 0L else bestFrom * FRAME_MS + CENTRE_MS
        val last = bestFrom + bestLength
        val endMs = last * FRAME_MS + if (last >= a.size - 1) 2 * CENTRE_MS else CENTRE_MS
        return Span(startMs, endMs)
    }

    /**
     * The part most of [found] agree on (each from a comparison with another episode): of the group
     * overlapping most, the longest on a tie, its median start and end; with how many agreed.
     */
    fun agreed(found: List<Span>): Pair<Span, Int>? {
        fun overlaps(a: Span, b: Span) = minOf(a.endMs, b.endMs) - maxOf(a.startMs, b.startMs) >= minOf(a.length, b.length) / 2
        val group = found.map { one -> found.filter { overlaps(one, it) } }
            .maxWithOrNull(compareBy<List<Span>> { it.size }.thenBy { g -> g.sumOf { it.length } / g.size }) ?: return null
        fun median(values: List<Long>) = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        return Span(median(group.map { it.startMs }), median(group.map { it.endMs })) to group.size
    }

    /** In-place radix-2 FFT; the size is a power of two. */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var size = 2
        while (size <= n) {
            val angle = -2 * PI / size
            val stepRe = cos(angle)
            val stepIm = sin(angle)
            for (start in 0 until n step size) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in start until start + size / 2) {
                    val other = k + size / 2
                    val r = re[other] * wRe - im[other] * wIm
                    val i = re[other] * wIm + im[other] * wRe
                    re[other] = re[k] - r
                    im[other] = im[k] - i
                    re[k] += r
                    im[k] += i
                    val next = wRe * stepRe - wIm * stepIm
                    wIm = wRe * stepIm + wIm * stepRe
                    wRe = next
                }
            }
            size = size shl 1
        }
    }
}
