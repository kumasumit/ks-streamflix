package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.server.domain.internetAddress
import com.ks.streamflix.server.domain.sharedAddress
import com.ks.streamflix.server.http.literalAddress
import java.net.Inet4Address
import java.net.InetAddress

// What can be said about reaching the server from outside without asking anyone outside
// (specs/endpoints.md). Nothing here looks a name up or contacts a service, and nothing here ever
// says that the port can be reached: only a paired device coming in from the internet shows that.

/** The public address as the owner typed it: a name or an address, with the router's port when it differs. */
internal data class PublicAddress(val host: String, val port: Int?) {
    /** The address when it was typed as numbers. */
    val literal: InetAddress? get() = literalAddress(host)

    private val written get() = if (':' in host) "[$host]" else host

    override fun toString() = if (port == null) written else "$written:$port"

    /** `host:port` for the apps, with [listening] where no other port was typed. */
    fun endpoint(listening: Int) = "$written:${port ?: listening}"

    companion object {
        private val LABEL = Regex("""[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?""")
        private val BRACKETED = Regex("""\[([^\]]+)](?::([0-9]{1,5}))?""")

        /** `home.example.org`, `203.0.113.7:443`, `2400:1::5` or `[2400:1::5]:443`; null for anything else. */
        fun parse(text: String): PublicAddress? {
            val typed = text.trim()
            BRACKETED.matchEntire(typed)?.let { m ->
                val host = m.groupValues[1]
                if (':' !in host || literalAddress(host) == null) return null
                return of(host, m.groupValues[2].ifEmpty { null })
            }
            // More than one colon: an IPv6 address on its own.
            if (typed.count { it == ':' } > 1) return if (literalAddress(typed) == null) null else PublicAddress(typed, null)
            val host = typed.substringBefore(':').removeSuffix(".")
            val name = host.length in 1..253 && host.split('.').all(LABEL::matches)
            // Numbers and dots must be a whole IPv4 address, never a name.
            if (!name || host.all { it.isDigit() || it == '.' } && literalAddress(host) == null) return null
            return of(host, if (':' in typed) typed.substringAfter(':') else null)
        }

        private fun of(host: String, port: String?): PublicAddress? {
            if (port == null) return PublicAddress(host, null)
            val number = port.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return PublicAddress(host, number)
        }
    }
}

/** One finding of the checks: a language-file key, whether it stands in the way, and its parameters. */
internal data class Finding(val key: String, val warning: Boolean = false, val params: Map<String, Any> = emptyMap())

/**
 * The IPv6 and CGNAT checks, from what the owner typed ([public], [router]: the internet address the
 * router's own page shows) and this computer's adapters ([interfaces], [ipv6]).
 */
internal fun reachFindings(public: PublicAddress?, router: InetAddress?, interfaces: List<InetAddress>, ipv6: List<InetAddress>, listensIpv6: Boolean): List<Finding> = buildList {
    val literal = public?.literal
    when {
        public == null -> add(Finding("remote.check.noAddress"))
        literal == null -> add(Finding("remote.check.name"))
        sharedAddress(literal) -> add(Finding("remote.check.publicShared", warning = true))
        !internetAddress(literal) -> add(Finding("remote.check.publicPrivate", warning = true))
    }
    when {
        router == null -> add(Finding("remote.check.noRouter"))
        sharedAddress(router) -> add(Finding("remote.check.cgnat", warning = true))
        !internetAddress(router) -> add(Finding("remote.check.doubleNat", warning = true))
        literal is Inet4Address && internetAddress(literal) && router is Inet4Address && literal != router -> add(Finding("remote.check.differs", warning = true))
        else -> add(Finding("remote.check.routerPublic"))
    }
    if (interfaces.any(::sharedAddress)) add(Finding("remote.check.computerShared"))
    when {
        ipv6.isEmpty() -> add(Finding("remote.check.noIpv6"))
        !listensIpv6 -> add(Finding("remote.check.ipv6Closed"))
        else -> add(Finding("remote.check.ipv6", params = mapOf("addresses" to ipv6.take(2).joinToString(", ") { it.hostAddress })))
    }
}

/**
 * Whether a request from [caller] shows that the server was reached from the internet: from an
 * internet address that is not the home's own, as the owner typed it ([own]) or as this computer's
 * IPv6 networks ([ipv6]) show it. A router that loops its public address back sends such a one.
 */
internal fun fromInternet(caller: InetAddress, own: List<InetAddress>, ipv6: List<InetAddress>): Boolean =
    internetAddress(caller) && caller !in own &&
        (caller is Inet4Address || ipv6.none { it !is Inet4Address && it.address.copyOf(8).contentEquals(caller.address.copyOf(8)) })
