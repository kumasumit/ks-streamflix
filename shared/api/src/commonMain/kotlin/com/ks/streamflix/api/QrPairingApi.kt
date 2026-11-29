package com.ks.streamflix.api

import kotlinx.serialization.Serializable

/**
 * Pairing by QR code (phase 2, train B; specs/qr-pairing.md). The dashboard on the server computer
 * shows a [PairingLink]; a phone or desktop app connects over TLS, accepts only the key the link
 * names, asks for a challenge and proves on the same connection that it holds the link's secret.
 * TVs keep the PIN ([PairingApi]). Numbers are lowercase hex.
 */
object QrPairingApi {
    const val BASE = "${ApiV1.BASE}/plugins/qr-pairing"
    /** `POST`, no body: a [QrChallenge] kept for this TLS connection only. */
    const val CHALLENGE = "$BASE/challenge"
    /** `POST` [QrProve] on the connection that got the challenge: [QrPaired]. */
    const val PROVE = "$BASE/prove"
}

/** [nonce] is good once, for one minute, on the connection it was sent on. */
@Serializable
data class QrChallenge(val nonce: String, val serverName: String, val apiVersion: Int, val dev: Boolean)

/** [proof]: HMAC-SHA256 under the link's secret over the server ID, the nonce and [deviceName]. */
@Serializable
data class QrProve(val deviceName: String, val proof: String)

/** [credential] is the device's own; [proof] shows the server holds the secret too. */
@Serializable
class QrPaired(val deviceId: Long, val serverName: String, val credential: String, val proof: String)

/**
 * What the QR code holds: the server ID (SHA-256 of its public key), a one-time [secret] of 128
 * random bits, when it expires ([expires], seconds since 1970, by the server's clock; the server
 * enforces it) and the server's local [addresses] (`IPv4:port`).
 *
 * As text: `ksstreamflix-pair:v1?s=<server ID>&k=<secret>&e=<expires>&a=<address>[&a=…]`, a DEV
 * build's with `ksstreamflix-dev-pair:`, so the two apps never take each other's codes.
 */
class PairingLink(val serverId: String, val secret: String, val expires: Long, val addresses: List<String>) {
    fun encode(dev: Boolean): String =
        "${scheme(dev)}:v1?s=$serverId&k=$secret&e=$expires" + addresses.joinToString("") { "&a=$it" }

    /** Never the secret: this may reach a log. */
    override fun toString() = "PairingLink(server=${serverId.take(8)}, addresses=$addresses)"

    companion object {
        const val MAX_ADDRESSES = 4
        const val MAX_LENGTH = 512

        fun scheme(dev: Boolean) = if (dev) "ksstreamflix-dev-pair" else "ksstreamflix-pair"

        private val serverIdShape = Regex("[0-9a-f]{64}")
        private val secretShape = Regex("[0-9a-f]{32}")
        private val number = Regex("[0-9]{1,12}")

        /** The link in [text] for this variant ([dev]), or null when it is anything else. Nothing is looked up. */
        fun parse(text: String, dev: Boolean): PairingLink? {
            val link = text.trim()
            val start = "${scheme(dev)}:v1?"
            if (link.length > MAX_LENGTH || !link.startsWith(start)) return null
            val values = link.substring(start.length).split('&').map {
                if ('=' !in it) return null
                it.substringBefore('=') to it.substringAfter('=')
            }.groupBy({ it.first }, { it.second })
            if (values.keys != setOf("s", "k", "e", "a")) return null
            val serverId = values.getValue("s").singleOrNull()?.takeIf(serverIdShape::matches) ?: return null
            val secret = values.getValue("k").singleOrNull()?.takeIf(secretShape::matches) ?: return null
            val expires = values.getValue("e").singleOrNull()?.takeIf(number::matches)?.toLong() ?: return null
            val addresses = values.getValue("a")
            if (addresses.size > MAX_ADDRESSES || !addresses.all(::isLocalAddress)) return null
            return PairingLink(serverId, secret, expires, addresses)
        }

        /** `IPv4:port` of a home network (or this device): a link never sends an app elsewhere. */
        fun isLocalAddress(address: String): Boolean {
            val parts = address.split(':')
            if (parts.size != 2) return false
            fun small(s: String, max: Int) = s.length in 1..5 && s.all { it in '0'..'9' } && (s == "0" || s[0] != '0') && s.toInt() <= max
            if (!small(parts[1], 65_535) || parts[1] == "0") return false
            val bytes = parts[0].split('.')
            if (bytes.size != 4 || !bytes.all { small(it, 255) }) return false
            val (a, b) = bytes[0].toInt() to bytes[1].toInt()
            return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
        }
    }
}
