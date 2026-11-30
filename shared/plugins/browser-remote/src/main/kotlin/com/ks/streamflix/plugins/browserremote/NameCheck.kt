package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.server.domain.internetAddress
import java.net.InetAddress

/** Why no certificate is asked for: a language-file key, and what was found. */
internal data class NameProblem(val error: String, val detail: String)

/**
 * Checked before a certificate is asked for (specs/plan-phase2.md, B4): the typed name leads to this
 * server's internet address. Nothing is contacted but the name service ([lookup]).
 *
 * The address is the one the administrator [typed], and those this computer's own adapters hold
 * ([own]). Behind a router's NAT, with nothing typed, the internet IPv4 address cannot be known
 * here; then only a name without an internet address, or one that cannot be looked up, is refused.
 */
internal fun nameProblem(name: CertName, typed: InetAddress?, own: List<InetAddress>, lookup: (String) -> List<InetAddress>): NameProblem? {
    fun sameFamily(a: InetAddress, b: InetAddress) = a.javaClass == b.javaClass
    val literal = name.address
    if (literal != null) {
        // An address given as the name is itself what the certificate is for.
        return if (typed != null && sameFamily(typed, literal) && typed != literal) elsewhere("${name.host} ≠ ${typed.hostAddress}") else null
    }
    val found = runCatching { lookup(name.host) }.getOrDefault(emptyList())
    if (found.isEmpty()) return NameProblem("browser.error.lookup", name.host)
    val shown = "${name.host} → ${found.joinToString { it.hostAddress }}"
    val public = found.filter(::internetAddress)
    if (public.isEmpty()) return elsewhere(shown)
    val known = listOfNotNull(typed) + own.filter(::internetAddress)
    if (public.any { it in known }) return null
    // Wrong when it differs from the typed address, or every address found is of a kind known here.
    val wrong = typed != null && public.any { sameFamily(it, typed) } || public.all { address -> known.any { sameFamily(it, address) } }
    return if (wrong) elsewhere("$shown ≠ ${known.joinToString { it.hostAddress }}") else null
}

private fun elsewhere(detail: String) = NameProblem("browser.error.elsewhere", detail)
