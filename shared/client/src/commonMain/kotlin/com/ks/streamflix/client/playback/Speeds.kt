package com.ks.streamflix.client.playback

/** The speeds offered while watching, in every app (the owner’s list). */
val watchingSpeeds = listOf(0.25f, 0.5f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f, 3.25f, 3.5f, 3.75f, 4f)

/** When a video at [positionMs] of [durationMs] ends if it plays on from [nowMs] at [speed]. */
fun endsAt(nowMs: Long, positionMs: Long, durationMs: Long, speed: Float): Long =
    nowMs + ((durationMs - positionMs).coerceAtLeast(0) / speed.coerceAtLeast(0.25f)).toLong()
