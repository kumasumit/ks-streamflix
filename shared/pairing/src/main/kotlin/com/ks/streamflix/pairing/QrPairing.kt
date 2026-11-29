package com.ks.streamflix.pairing

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The proofs of pairing by QR code (specs/qr-pairing.md), the same code on the server and the
 * device: HMAC-SHA256 (the platform's) under the code's one-time secret, over length-prefixed
 * fields, so no two lists of fields give the same message.
 *
 * What ties a proof to one TLS session: the device sends it only on a connection whose server key
 * hashes to the code's server ID, and the server takes it only with a nonce it issued on that same
 * connection, once.
 */
object QrPairing {
    private const val LABEL = "ks-streamflix qr pairing v1"

    /** The device's proof that it holds [secret]. */
    fun deviceProof(secret: String, serverId: String, nonce: String, deviceName: String): String =
        mac(secret, listOf(LABEL, "device", serverId, nonce, deviceName))

    /** The server's proof, over the credential it issues too. */
    fun serverProof(secret: String, serverId: String, nonce: String, deviceName: String, deviceId: Long, credential: String): String =
        mac(secret, listOf(LABEL, "server", serverId, nonce, deviceName, deviceId.toString(), credential))

    /** Compared in constant time. */
    fun matches(expected: String, received: String): Boolean = MessageDigest.isEqual(expected.toByteArray(), received.toByteArray())

    private fun mac(secret: String, fields: List<String>): String {
        val message = java.io.ByteArrayOutputStream()
        val out = java.io.DataOutputStream(message)
        fields.forEach { field ->
            val bytes = field.toByteArray()
            out.writeInt(bytes.size)
            out.write(bytes)
        }
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.unhex(), "HmacSHA256")) }
        return mac.doFinal(message.toByteArray()).hex()
    }
}
