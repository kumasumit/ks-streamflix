package com.ks.streamflix.server.domain

import com.ks.streamflix.api.PairDone
import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairStarted
import com.ks.streamflix.pairing.Pairing
import com.ks.streamflix.pairing.PairingException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * PIN pairing on the server (specs/plan-phase1-security.md). The owner opens a pairing window for
 * one user on the server computer; it shows a random 4-digit PIN for 5 minutes. A device runs
 * J-PAKE with it ([start], [finish]). The window allows 3 wrong PINs and one success, and the
 * server allows at most 10 failed pairings an hour in all, so the PIN cannot be guessed online.
 */
class PairingService(
    private val auth: AuthService,
    private val serverId: String,
    private val serverName: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    /** Phase 2, train D: a caller's wrong PINs also lock it out, for longer each time. */
    hardened: Boolean = false,
) {
    companion object {
        const val WINDOW_MILLIS = 5 * 60_000L
        const val ATTEMPTS = 3
        const val FAILURES_PER_HOUR = 10
        private const val RUN_MILLIS = 60_000L
        /** Train D: a caller's wrong tries, across windows, before it is locked out. */
        const val CALLER_ATTEMPTS = 5
        const val LOCKOUT_MILLIS = 5 * 60_000L
        const val LONGEST_LOCKOUT_MILLIS = 16L * 60 * 60 * 1000
    }

    /** The open pairing window: its PIN, for which user, until when, and wrong PINs so far. */
    data class Window(val pin: String, val userId: Long, val expires: Long, val failures: Int = 0)

    private class Run(val participant: Pairing.Participant, val deviceName: String, val userId: Long, val started: Long)

    @Volatile private var window: Window? = null
    /** The DEV test server's window (SF-024): fixed PIN, for one user, never expires and reopens after use. */
    @Volatile private var fixed: Window? = null
    private val runs = ConcurrentHashMap<String, Run>()
    private val failures = CopyOnWriteArrayList<Long>()
    private val callers = if (hardened) AttemptLimit(clock, CALLER_ATTEMPTS, LOCKOUT_MILLIS, LONGEST_LOCKOUT_MILLIS) else null

    private fun checkCaller(caller: String) {
        if (callers?.locked(caller) == true) throw DomainException("pair.error.tooMany", DomainException.Kind.TOO_MANY)
    }

    /** Opens a window for [userId] (closing any other) and returns it, PIN included, to show the owner. */
    suspend fun open(userId: Long): Window {
        auth.user(userId)
        runs.clear()
        return Window(Pairing.newPin(random), userId, clock() + WINDOW_MILLIS).also { window = it }
    }

    /** The open window, if any (null after it expires, closes or pairs). */
    fun current(): Window? = window?.takeIf { it.expires > clock() }

    /** DEV test server only (the caller checks): [pin] pairs devices as [userId], every time, until [clearFixed]. */
    fun openFixed(userId: Long, pin: String) {
        fixed = Window(pin, userId, Long.MAX_VALUE)
        window = fixed
        runs.clear()
    }

    fun close() {
        window = fixed
        runs.clear()
    }

    /** Step 1: the device's J-PAKE round 1 in, the server's rounds 1 and 2 out. */
    fun start(request: PairStart, caller: String = ""): PairStarted {
        checkCaller(caller)
        val w = current() ?: throw DomainException("pair.error.none", DomainException.Kind.NOT_FOUND)
        checkBudget()
        val now = clock()
        runs.entries.removeIf { now - it.value.started > RUN_MILLIS }
        if (runs.size >= ATTEMPTS) throw DomainException("pair.error.tooMany", DomainException.Kind.TOO_MANY)
        val participant = Pairing.Participant(Pairing.SERVER, w.pin, random)
        try {
            if (request.round1.participant != Pairing.CLIENT) throw PairingException("unexpected participant")
            participant.receive(request.round1)
        } catch (e: PairingException) {
            throw DomainException("pair.error.invalid", DomainException.Kind.BAD_REQUEST)
        }
        val id = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also(random::nextBytes))
        val round2 = participant.round2()
        runs[id] = Run(participant, request.deviceName, w.userId, now)
        return PairStarted(id, participant.round1, round2)
    }

    /**
     * Step 2: the device's round 2 and confirmation in; on success the device's credential, sealed
     * with the pairing key. [certificateFingerprint] is the server's own certificate: a device that
     * saw another one (a machine in the middle) derived another key, and its confirmation fails.
     */
    suspend fun finish(request: PairFinish, certificateFingerprint: String, caller: String = ""): PairDone {
        checkCaller(caller)
        val run = runs.remove(request.pairingId) ?: throw DomainException("pair.error.none", DomainException.Kind.NOT_FOUND)
        val w = current() ?: throw DomainException("pair.error.none", DomainException.Kind.NOT_FOUND)
        val key = try {
            if (request.round2.participant != Pairing.CLIENT) throw PairingException("unexpected participant")
            run.participant.receive(request.round2)
            run.participant.key(certificateFingerprint)
        } catch (e: PairingException) {
            null
        }
        if (key == null || !Pairing.confirmMatches(key, Pairing.CLIENT, request.pairingId, request.confirm)) {
            failed(w)
            callers?.failed(caller)
            throw DomainException("pair.error.wrongPin", DomainException.Kind.UNAUTHORIZED)
        }
        // One success per window: it closes now. The DEV test server's fixed window reopens at once and must not drop the
        // other devices that are in the middle of pairing with it (SF-055).
        if (fixed != null) window = fixed else close()
        callers?.succeeded(caller)
        val (deviceId, credential) = auth.addDevice(run.userId, run.deviceName)
        return PairDone(serverId, serverName(), deviceId, Pairing.confirm(key, Pairing.SERVER, request.pairingId), Pairing.seal(key, credential.toByteArray(), random))
    }

    private fun failed(w: Window) {
        failures += clock()
        val next = w.copy(failures = w.failures + 1)
        window = if (next.failures >= ATTEMPTS) fixed.also { runs.clear() } else next
    }

    private fun checkBudget() {
        val now = clock()
        failures.removeIf { now - it > 3600_000L }
        if (failures.size >= FAILURES_PER_HOUR) throw DomainException("pair.error.tooMany", DomainException.Kind.TOO_MANY)
    }
}
