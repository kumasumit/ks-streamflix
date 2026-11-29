package com.ks.streamflix.plugins.playbackmarks

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Music-like test audio: a new chord of three tones and some noise every quarter second, the same for the same seed. */
object TestSound {
    const val RATE = AudioMatch.SAMPLE_RATE

    fun music(seed: Int, millis: Int): ShortArray {
        val random = Random(seed)
        val out = ShortArray((millis.toLong() * RATE / 1000).toInt())
        var tones = emptyList<Pair<Double, Double>>()
        for (i in out.indices) {
            if (i % (RATE / 4) == 0) tones = List(3) { random.nextDouble(300.0, 3000.0) to random.nextDouble(1500.0, 6000.0) }
            var sample = random.nextDouble(-400.0, 400.0)
            tones.forEach { (frequency, loudness) -> sample += loudness * sin(2 * PI * frequency * i / RATE) }
            out[i] = sample.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    fun join(vararg parts: ShortArray): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var at = 0
        parts.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    fun pcm(samples: ShortArray): ByteArray = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach(::putShort) }.array()

    fun wav(file: File, samples: ShortArray) {
        val data = pcm(samples)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray()).putInt(16)
        header.putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.size)
        file.writeBytes(header.array() + data)
    }
}
