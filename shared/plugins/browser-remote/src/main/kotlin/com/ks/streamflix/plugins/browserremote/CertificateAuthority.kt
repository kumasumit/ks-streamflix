package com.ks.streamflix.plugins.browserremote

import org.shredzone.acme4j.AccountBuilder
import org.shredzone.acme4j.Identifier
import org.shredzone.acme4j.Session
import org.shredzone.acme4j.Status
import org.shredzone.acme4j.challenge.Http01Challenge
import java.security.KeyPair
import java.security.cert.X509Certificate
import java.time.Duration

/** Where the answers to the authority's HTTP check are published while an order runs. */
internal fun interface ChallengeBoard {
    fun publish(token: String, answer: String)
}

/** An order that did not end in a certificate. [message] is the authority's or the library's own words. */
internal class OrderFailed(message: String) : Exception(message)

internal fun interface CertificateAuthority {
    /**
     * A certificate for [name] and [key], with its chain, proving control of the name by an HTTP
     * answer on [board]. Blocks; ends as soon as it can once [wanted] says no or the thread is
     * interrupted. Only ever called after the owner accepted the authority's terms.
     */
    fun order(name: CertName, accountKey: KeyPair, key: KeyPair, board: ChallengeBoard, wanted: () -> Boolean): List<X509Certificate>
}

/**
 * An ACME certificate authority (RFC 8555) through the acme4j library, by the HTTP-01 check, which
 * works for a name and for an IP address alike. For an address the authority's short-lived profile
 * is asked for, the only one Let's Encrypt gives addresses. No e-mail address or other contact is
 * sent.
 */
internal class AcmeAuthority(
    private val directory: String = LETS_ENCRYPT,
    private val wait: Duration = Duration.ofMinutes(2),
) : CertificateAuthority {
    override fun order(name: CertName, accountKey: KeyPair, key: KeyPair, board: ChallengeBoard, wanted: () -> Boolean): List<X509Certificate> {
        fun check() {
            if (!wanted() || Thread.currentThread().isInterrupted) throw OrderFailed("Stopped")
        }
        check()
        val session = Session(directory)
        session.networkSettings().timeout = Duration.ofSeconds(30)
        // An account for this key; the authority gives the same one again.
        val account = AccountBuilder().useKeyPair(accountKey).agreeToTermsOfService().create(session)
        check()
        val address = name.address
        val builder = account.newOrder().identifier(if (address != null) Identifier.ip(address) else Identifier.dns(name.host))
        if (address != null) builder.profile(SHORT_LIVED)
        val order = builder.create()
        for (authorization in order.authorizations) {
            check()
            if (authorization.status == Status.VALID) continue
            val challenge = authorization.findChallenge(Http01Challenge::class.java)
                .orElseThrow { OrderFailed("The authority offers no HTTP check for this name") }
            board.publish(challenge.token, challenge.authorization)
            challenge.trigger()
            if (authorization.waitForCompletion(wait) != Status.VALID) {
                val why = challenge.also { runCatching { it.fetch() } }.error.map { it.toString() }.orElse("The check did not pass")
                throw OrderFailed(why)
            }
        }
        check()
        if (order.waitUntilReady(wait) != Status.READY) throw OrderFailed(order.error.map { it.toString() }.orElse("The order was not ready"))
        order.execute(key)
        if (order.waitForCompletion(wait) != Status.VALID) throw OrderFailed(order.error.map { it.toString() }.orElse("The order failed"))
        check()
        return order.certificate.certificateChain
    }

    companion object {
        const val LETS_ENCRYPT = "acme://letsencrypt.org"
        const val SHORT_LIVED = "shortlived"
    }
}
