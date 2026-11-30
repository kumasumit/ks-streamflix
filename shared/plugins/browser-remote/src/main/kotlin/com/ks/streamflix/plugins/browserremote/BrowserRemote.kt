package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.secrets.SecretUnavailableException
import com.ks.streamflix.server.domain.internetAddress
import com.ks.streamflix.server.http.literalAddress
import com.ks.streamflix.server.http.BrowserCertificate
import com.ks.streamflix.server.http.BrowserListener
import com.ks.streamflix.server.plugin.RemoteSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path

/**
 * Whether browser remote access is on, and its certificate: ordered, renewed and replaced without
 * anyone doing anything (specs/browser-remote.md). Off until the administrator, on the server
 * computer, accepts the certificate authority's terms and turns it on; the authority is contacted
 * only while it is on. The browser port is open only with a certificate that is valid now. An
 * unreadable settings file means off.
 */
internal class BrowserRemote(
    private val file: Path,
    private val keys: KeyStorage,
    private val listener: BrowserListener,
    private val authority: CertificateAuthority,
    /** What the listener serves with a certificate. */
    private val serve: (CertName, BrowserCertificate) -> com.ks.streamflix.server.http.BrowserSite,
    private val clock: () -> Long,
    /** How often the certificate is looked at; 0: only when asked (tests). */
    private val checkMillis: Long,
    /** The name service, and this computer's own addresses: for the check before an order ([nameProblem]). */
    private val lookup: (String) -> List<InetAddress>,
    private val ownAddresses: () -> List<InetAddress>,
) : RemoteSwitch, AutoCloseable {
    @Serializable
    data class Saved(
        val enabled: Boolean = false,
        val name: String? = null,
        val port: Int? = null,
        val challengePort: Int? = null,
        /** The internet address as the administrator typed it, or null. */
        val address: String? = null,
        /** When the administrator accepted the authority's terms. */
        val termsAccepted: Long? = null,
        val lastTry: Long? = null,
        /** No order before this time. */
        val nextTry: Long = 0,
        val failures: Int = 0,
        /** Why the last order failed: a language-file key and the authority's words. */
        val error: String? = null,
        val detail: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }
    @Volatile var saved: Saved = runCatching { json.decodeFromString<Saved>(Files.readString(file)) }.getOrDefault(Saved())
        private set

    /** Set once the server listens. */
    @Volatile var defaultPort = 0
    @Volatile var defaultChallengePort = 0

    val port: Int get() = saved.port ?: defaultPort
    val challengePort: Int get() = saved.challengePort ?: defaultChallengePort
    val name: CertName? get() = saved.name?.let(CertName::parse)
    override val isOn: Boolean get() = saved.let { it.enabled && it.termsAccepted != null }

    /** The browser port really open now, or null. */
    val listeningOn: Int? get() = listener.port
    /** The certificate in use, for the dashboard. */
    @Volatile var certificate: BrowserCertificate? = null
        private set
    @Volatile var ordering = false
        private set
    /** Why the port is not open although there is a certificate: a language-file key. */
    @Volatile var openError: String? = null
        private set

    val challenges = ChallengeListener()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** One look at a time. */
    private val looking = Mutex()
    /** Raised by every change at the computer: what was started before it counts no more. */
    @Volatile private var generation = 0
    /** The order on its way, so "stop" interrupts it. */
    private var asking: Job? = null

    /** At the server's start: opens the port with a kept certificate, and keeps it renewed. */
    fun resume() {
        if (checkMillis <= 0) return
        scope.launch {
            while (isActive) {
                try {
                    look()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The next look tries again.
                    System.err.println("The certificate for browser remote access could not be looked at (${e.javaClass.simpleName})")
                }
                delay(checkMillis)
            }
        }
    }

    /**
     * Turns it on for [typed] (a name or address, with the public port when it is not 443), once
     * [accepted] says the administrator accepts the authority's terms. [address] is the internet
     * address, if the administrator knows it. Returns an error key, or null; the certificate is then
     * ordered in the background.
     */
    @Synchronized
    fun turnOn(typed: String, port: Int, challengePort: Int, accepted: Boolean, address: String = ""): String? {
        val name = CertName.parse(typed) ?: return "browser.error.name"
        val internet = address.trim().ifEmpty { null }?.let { literalAddress(it)?.takeIf(::internetAddress)?.hostAddress ?: return "browser.error.address" }
        if (port !in 1..65_535 || challengePort !in 1..65_535 || port == challengePort) return "browser.error.ports"
        if (!accepted) return "browser.error.terms"
        val now = clock()
        end()
        val last = saved.lastTry
        // Turning it off and on again never asks an authority that just refused any faster.
        val next = if (saved.failures > 0 && last != null) last + MANUAL_SPACING else 0
        return try {
            save(saved.copy(enabled = true, name = name.toString(), port = port, challengePort = challengePort,
                address = internet, termsAccepted = now, nextTry = next, error = null, detail = null))
            if (checkMillis > 0) scope.launch { look() }
            null
        } catch (_: java.io.IOException) {
            "common.error.generic"
        }
    }

    /** Closed first, then saved: it closes even when saving fails. */
    @Synchronized
    override fun turnOff() {
        end()
        saved = saved.copy(enabled = false, termsAccepted = null)
        runCatching { save(saved) }.onFailure { System.err.println("Browser remote access is stopped, but that could not be saved (${it.javaClass.simpleName})") }
    }

    /** Stops what runs and closes both ports. */
    private fun end() {
        generation++
        asking?.cancel()
        asking = null
        ordering = false
        openError = null
        challenges.close()
        listener.stop()
        certificate = null
    }

    override fun close() {
        synchronized(this) { end() }
        scope.cancel()
    }

    /**
     * One look: opens the port with a valid certificate, closes it when that has run out, and orders
     * a new one when it is time. Does nothing while off.
     */
    suspend fun look() = looking.withLock {
        val mine = generation
        val settings = saved
        val name = name
        if (!isOn || name == null) return@withLock
        val kept = try {
            keys.certificate()?.takeIf { name.covers(it.chain[0]) }
        } catch (_: SecretUnavailableException) {
            // Nothing is replaced, and the authority is not asked for what could not be kept.
            fail(mine, "browser.error.key", null)
            return@withLock
        }
        val now = clock()
        val usable = kept?.takeIf { validAt(it, now) }
        serveWith(mine, name, usable)
        if (usable != null && now < renewAt(usable)) return@withLock
        if (now < settings.nextTry) return@withLock
        order(mine, name)
    }

    private suspend fun order(mine: Int, name: CertName) {
        // Before the authority hears of it: does the name lead here? Nothing counts against the next order.
        val typed = saved.address?.let(::literalAddress)
        val problem = withContext(Dispatchers.IO) { nameProblem(name, typed, ownAddresses(), lookup) }
        if (problem != null) {
            refuse(mine, problem)
            return
        }
        try {
            synchronized(this) {
                if (mine != generation) return
                // Kept before asking, so a restart in the middle does not ask again at once.
                val now = clock()
                save(saved.copy(lastTry = now, nextTry = now + backoff(saved.failures + 1)))
                ordering = true
            }
            val account = keys.accountKey()
            val key = KeyStorage.newKey()
            synchronized(this) {
                if (mine != generation) return
                try {
                    challenges.open(listener.bindAddresses, challengePort)
                } catch (_: Exception) {
                    fail(mine, "browser.error.challengePort", null)
                    return
                }
            }
            val order = synchronized(this) {
                if (mine != generation) return
                scope.async { runInterruptible { authority.order(name, account, key, challenges) { mine == generation } } }.also { asking = it }
            }
            val chain = order.await()
            val fresh = BrowserCertificate(key.private, chain)
            val now = clock()
            if (chain.isEmpty() || !chain[0].publicKey.encoded.contentEquals(key.public.encoded) || !name.covers(chain[0]) || !validAt(fresh, now)) {
                fail(mine, "browser.error.certificate", null)
                return
            }
            synchronized(this) {
                if (mine != generation) return
                keys.save(key, chain)
                save(saved.copy(failures = 0, nextTry = now + SPACING, error = null, detail = null))
            }
            serveWith(mine, name, fresh)
        } catch (_: CancellationException) {
            // Only the order was stopped, unless the caller was too.
            currentCoroutineContext().ensureActive()
        } catch (_: SecretUnavailableException) {
            fail(mine, "browser.error.key", null)
        } catch (e: Exception) {
            fail(mine, "browser.error.authority", (e.message ?: e.javaClass.simpleName).take(MAX_DETAIL))
        } finally {
            synchronized(this) {
                if (mine == generation) {
                    ordering = false
                    challenges.close()
                }
            }
        }
    }

    /** Opens, renews or closes the browser port for [usable]. */
    @Synchronized
    private fun serveWith(mine: Int, name: CertName, usable: BrowserCertificate?) {
        if (mine != generation) return
        if (usable == null) {
            listener.stop()
            certificate = null
            return
        }
        val serving = certificate
        if (listener.port != null && serving != null) {
            if (!serving.chain[0].encoded.contentEquals(usable.chain[0].encoded)) listener.renew(usable)
        } else {
            val opened = runCatching { listener.start(port, serve(name, usable)) }
            openError = if (opened.isSuccess) null else "browser.error.port"
            if (opened.isFailure) {
                System.err.println("Browser remote access is on, but port $port could not be opened (${opened.exceptionOrNull()?.javaClass?.simpleName})")
                certificate = null
                return
            }
        }
        certificate = usable
    }

    @Synchronized
    private fun fail(mine: Int, error: String, detail: String?) {
        if (mine != generation) return
        val now = clock()
        val failures = saved.failures + 1
        runCatching { save(saved.copy(failures = failures, lastTry = now, nextTry = now + backoff(failures), error = error, detail = detail)) }
        System.err.println("The certificate for browser remote access could not be had ($error)${detail?.let { ": $it" } ?: ""}")
    }

    /** The name does not lead here: said on the page, and looked up again soon. */
    @Synchronized
    private fun refuse(mine: Int, problem: NameProblem) {
        if (mine != generation) return
        runCatching { save(saved.copy(nextTry = clock() + CHECK_SPACING, error = problem.error, detail = problem.detail.take(MAX_DETAIL))) }
        System.err.println("No certificate was asked for: the name for browser remote access does not lead here (${problem.error})")
    }

    private fun save(value: Saved) {
        com.ks.streamflix.secrets.ProtectedSecrets.replace(file, json.encodeToString(Saved.serializer(), value).toByteArray())
        saved = value
    }

    companion object {
        private const val HOUR = 3_600_000L
        /** After a success, no further order for this long, whatever the certificate says. */
        const val SPACING = HOUR
        /** The shortest time between a failed order and one asked for at the computer. */
        const val MANUAL_SPACING = 15L * 60 * 1000
        /** After a name that did not lead here, before it is looked up again. */
        const val CHECK_SPACING = 5L * 60 * 1000
        const val LONGEST_BACKOFF = 12 * HOUR
        private const val MAX_DETAIL = 400
        /** An authority's clock may be a little ahead of this computer's. */
        private const val SKEW = HOUR

        /** 1 h after the first failure, doubling up to 12 h: well inside the authority's limits. */
        fun backoff(failures: Int): Long = (HOUR shl (failures - 1).coerceIn(0, 10)).coerceAtMost(LONGEST_BACKOFF)

        fun validAt(certificate: BrowserCertificate, now: Long): Boolean =
            certificate.chain[0].let { it.notBefore.time <= now + SKEW && now < it.notAfter.time }

        /** With a third of its life left: about two days ahead for a 160-hour certificate, 30 for a 90-day one. */
        fun renewAt(certificate: BrowserCertificate): Long =
            certificate.chain[0].let { it.notAfter.time - (it.notAfter.time - it.notBefore.time) / 3 }
    }
}
