package com.ks.streamflix.server.domain

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The streams each paired device has open (file answers, HLS segments). Revoking a device cancels
 * them, which closes their connections at once (specs/plan-phase1-security.md: within 15 seconds).
 */
class OpenStreams {
    private val byDevice = ConcurrentHashMap<Long, MutableSet<Job>>()

    /** Runs [block] (sending a stream to [deviceId]) so that [close] can stop it. */
    suspend fun <T> track(deviceId: Long?, block: suspend () -> T): T {
        if (deviceId == null) return block()
        val job = currentCoroutineContext()[Job] ?: return block()
        val jobs = byDevice.computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }
        jobs += job
        try {
            return block()
        } finally {
            jobs -= job
        }
    }

    /** How many streams [deviceId] has open now. */
    fun count(deviceId: Long): Int = byDevice[deviceId]?.size ?: 0

    /** Stops every open stream of [deviceIds]. */
    fun close(deviceIds: Set<Long>) {
        deviceIds.forEach { id -> byDevice.remove(id)?.forEach { it.cancel() } }
    }
}
