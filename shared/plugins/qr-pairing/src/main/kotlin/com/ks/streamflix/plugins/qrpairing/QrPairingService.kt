package com.ks.streamflix.plugins.qrpairing

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairingLink
import com.ks.streamflix.api.QrChallenge
import com.ks.streamflix.api.QrPaired
import com.ks.streamflix.api.QrProve
import com.ks.streamflix.pairing.QrPairing
import com.ks.streamflix.pairing.hex
import com.ks.streamflix.server.domain.AttemptLimit
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.PairingService
import com.ks.streamflix.server.plugin.Core
import java.security.SecureRandom

/** The challenge kept on one connection. */
class Issued(val nonce: String, val expires: Long)

/**
 * Pairing by QR code on the server (specs/qr-pairing.md). The owner opens a window for one user on
 * the server computer; it holds a one-time secret of 128 random bits for 5 minutes. It closes on the
 * first success and after 3 wrong proofs, and at most 10 proofs an hour may fail. The secret is kept
 * in memory only and never logged.
 */
class QrPairingService(
    private val core: Core,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    companion object {
        const val WINDOW_MILLIS = 5 * 60_000L
        const val CHALLENGE_MILLIS = 60_000L
        const val ATTEMPTS = 3
        const val FAILURES_PER_HOUR = 10
        private const val NAME_MAX = 64
    }

    /** The open window. [userSince] tells the user from a later one who reuses the ID. */
    class Window(val secret: String, val userId: Long, val userSince: Long, val expires: Long) {
        var failures = 0
    }

    private var window: Window? = null
    private val failures = ArrayList<Long>()
    /** Phase 2, train D: a caller's wrong proofs also lock it out, for longer each time. */
    private val callers = if (core.hardened) AttemptLimit(clock, PairingService.CALLER_ATTEMPTS, PairingService.LOCKOUT_MILLIS, PairingService.LONGEST_LOCKOUT_MILLIS) else null
    /** The name of the device the last window paired, for the owner's page. */
    @Volatile var paired: String? = null
        private set

    /** Opens a window for [userId], ending any other and its secret. */
    suspend fun open(userId: Long): Window {
        core.auth.user(userId)
        val since = core.auth.userCreatedAt(userId) ?: throw gone()
        val fresh = Window(random(16), userId, since, clock() + WINDOW_MILLIS)
        synchronized(this) {
            window = fresh
            paired = null
        }
        return fresh
    }

    /** The open window, if any (null once it expires, closes or pairs). */
    @Synchronized
    fun current(): Window? = window?.takeIf { it.expires > clock() }.also { window = it }

    @Synchronized
    fun close() {
        window = null
        paired = null
    }

    /** The link for [window], for a server reached at [addresses]. */
    fun link(window: Window, serverId: String, addresses: List<String>) =
        PairingLink(serverId, window.secret, window.expires / 1000, addresses.take(PairingLink.MAX_ADDRESSES))

    /** Step 1: a new nonce, which [keep] ties to the request's connection. */
    suspend fun challenge(keep: (Issued) -> Unit): QrChallenge {
        synchronized(this) {
            current() ?: throw gone()
            checkBudget()
        }
        val info = core.info()
        val issued = Issued(random(32), clock() + CHALLENGE_MILLIS)
        keep(issued)
        return QrChallenge(issued.nonce, info.name, ApiV1.VERSION, info.dev)
    }

    /**
     * Step 2: [issued] is the nonce taken from this request's connection (null: none was issued
     * here, so nothing is checked and nothing counts). A right proof spends the secret.
     */
    suspend fun prove(request: QrProve, issued: Issued?, caller: String = ""): QrPaired {
        if (issued == null || issued.expires <= clock()) throw DomainException("qr.error.session", DomainException.Kind.CONFLICT)
        val info = core.info()
        val spent = synchronized(this) {
            val open = current() ?: throw gone()
            checkBudget()
            if (callers?.locked(caller) == true) throw DomainException("qr.error.tooMany", DomainException.Kind.TOO_MANY)
            val right = request.deviceName.length <= NAME_MAX &&
                QrPairing.matches(QrPairing.deviceProof(open.secret, info.serverId, issued.nonce, request.deviceName), request.proof)
            if (!right) {
                failures += clock()
                callers?.failed(caller)
                if (++open.failures >= ATTEMPTS) window = null
                throw DomainException("qr.error.wrong", DomainException.Kind.UNAUTHORIZED)
            }
            // Spent now, before anything can fail: no second use, even at the same time.
            window = null
            callers?.succeeded(caller)
            open
        }
        if (core.auth.userCreatedAt(spent.userId) != spent.userSince) throw gone()
        val (deviceId, credential) = core.auth.addDevice(spent.userId, request.deviceName)
        paired = request.deviceName.trim().ifEmpty { "Device" }
        val proof = QrPairing.serverProof(spent.secret, info.serverId, issued.nonce, request.deviceName, deviceId, credential)
        return QrPaired(deviceId, info.name, credential, proof)
    }

    private fun gone() = DomainException("qr.error.none", DomainException.Kind.NOT_FOUND)

    private fun checkBudget() {
        val now = clock()
        failures.removeIf { now - it > 3600_000L }
        if (failures.size >= FAILURES_PER_HOUR) throw DomainException("qr.error.tooMany", DomainException.Kind.TOO_MANY)
    }

    private fun random(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).hex()
}
