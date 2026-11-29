package com.ks.streamflix.server.domain

/**
 * Exponential lockout and an overall cap for guessing (phase 2, train D; specs/remote-listener.md).
 * [attempts] failures of one caller lock it for [lockMillis]; each further lockout doubles that, up
 * to [longestMillis]. [overall] failures of all callers within an hour lock everyone until the hour
 * has passed. A success, or [longestMillis] without a failure after a lock ends, starts a caller
 * afresh. Kept in memory, for at most [callers] callers.
 */
class AttemptLimit(
    private val clock: () -> Long,
    private val attempts: Int,
    private val lockMillis: Long,
    private val longestMillis: Long,
    private val overall: Int = Int.MAX_VALUE,
    private val callers: Int = 4_096,
) {
    private class Tries(var count: Int = 0, var lockouts: Int = 0, var lockedUntil: Long = 0, var last: Long = 0)

    /** The one used longest ago goes first. */
    private val tries = LinkedHashMap<String, Tries>(16, 0.75f, true)
    private val recent = ArrayDeque<Long>()

    @Synchronized
    fun locked(caller: String): Boolean {
        val now = clock()
        while (recent.isNotEmpty() && now - recent.first() >= HOUR_MILLIS) recent.removeFirst()
        return recent.size >= overall || (tries[caller]?.lockedUntil ?: 0) > now
    }

    @Synchronized
    fun failed(caller: String) {
        val now = clock()
        if (overall != Int.MAX_VALUE) {
            recent.addLast(now)
            while (recent.size > overall) recent.removeFirst()
        }
        val mine = tries[caller]?.takeIf { now - maxOf(it.last, it.lockedUntil) < longestMillis } ?: Tries().also { tries[caller] = it }
        mine.last = now
        if (++mine.count >= attempts) {
            mine.count = 0
            mine.lockedUntil = now + (lockMillis shl minOf(mine.lockouts++, MAX_DOUBLINGS)).coerceAtMost(longestMillis)
        }
        while (tries.size > callers) tries.remove(tries.keys.first())
    }

    @Synchronized
    fun succeeded(caller: String) {
        tries.remove(caller)
    }

    private companion object {
        const val HOUR_MILLIS = 60L * 60 * 1000
        const val MAX_DOUBLINGS = 20
    }
}
