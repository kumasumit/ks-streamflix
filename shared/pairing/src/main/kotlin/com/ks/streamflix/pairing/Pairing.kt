package com.ks.streamflix.pairing

import com.ks.streamflix.api.JpakeRound1
import com.ks.streamflix.api.JpakeRound2
import org.bouncycastle.crypto.CryptoException
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The pairing protocol (specs/plan-phase1-security.md), the same code on the server and the device.
 *
 * J-PAKE (RFC 8236) over Bouncy Castle's NIST 3072-bit prime-order group (128-bit security): an
 * eavesdropper learns nothing about the PIN, and an active attacker gets one guess per run (the
 * server allows 3 per pairing). The finite-field variant is used because Bouncy Castle's EC J-PAKE
 * payloads cannot be rebuilt from the wire through its public API.
 *
 * The J-PAKE keying material is turned into the pairing key with HKDF-SHA256, salted with the
 * fingerprint of the server certificate that side sees. So a machine in the middle, which has to
 * show the device its own certificate, ends with a different key and both confirmations fail.
 */
object Pairing {
    const val SERVER = "server"
    const val CLIENT = "client"
    private const val INFO = "ks-streamflix pairing v1"

    /** One side of a J-PAKE run with [pin]. Order: [round1] is made first; receive the other's round 1, make [round2], then receive the other's round 2. */
    class Participant(val id: String, pin: String, random: SecureRandom = SecureRandom()) {
        private val jpake = JPAKEParticipant(id, pin.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072, SHA256Digest(), random)

        /** This side's round 1, made first (Bouncy Castle checks the other side's only after it). */
        val round1: JpakeRound1 = jpake.createRound1PayloadToSend().let {
            JpakeRound1(it.participantId, it.gx1.hex(), it.gx2.hex(), it.knowledgeProofForX1.map { n -> n.hex() }, it.knowledgeProofForX2.map { n -> n.hex() })
        }

        /** @throws PairingException when the other side's round 1 is not valid. */
        fun receive(round: JpakeRound1) = check {
            jpake.validateRound1PayloadReceived(
                JPAKERound1Payload(round.participant, round.gx1.big(), round.gx2.big(), round.proofX1.map { it.big() }.toTypedArray(), round.proofX2.map { it.big() }.toTypedArray()),
            )
        }

        fun round2(): JpakeRound2 = jpake.createRound2PayloadToSend().let {
            JpakeRound2(it.participantId, it.a.hex(), it.knowledgeProofForX2s.map { n -> n.hex() })
        }

        /** @throws PairingException when the other side's round 2 is not valid. */
        fun receive(round: JpakeRound2) = check {
            jpake.validateRound2PayloadReceived(JPAKERound2Payload(round.participant, round.a.big(), round.proofX2s.map { it.big() }.toTypedArray()))
        }

        /** The pairing key: the J-PAKE keying material, bound to the certificate fingerprint this side sees. */
        fun key(certificateFingerprint: String): ByteArray =
            hkdf(jpake.calculateKeyingMaterial().toByteArray(), certificateFingerprint.toByteArray(), INFO.toByteArray(), 32)

        private fun check(block: () -> Unit) = try {
            block()
        } catch (e: CryptoException) {
            throw PairingException(e.message ?: "invalid J-PAKE payload")
        } catch (e: IllegalArgumentException) {
            throw PairingException(e.message ?: "invalid J-PAKE payload")
        }
    }

    /** The confirmation one side sends: proves it holds the same key (same PIN, same certificate). */
    fun confirm(key: ByteArray, side: String, pairingId: String): String = hmac(key, "confirm|$side|$pairingId".toByteArray()).hex()

    fun confirmMatches(key: ByteArray, side: String, pairingId: String, received: String): Boolean =
        MessageDigest.isEqual(confirm(key, side, pairingId).toByteArray(), received.toByteArray())

    /** AES-256-GCM under [key]: hex of nonce || ciphertext. */
    fun seal(key: ByteArray, plaintext: ByteArray, random: SecureRandom = SecureRandom()): String {
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }
        return (nonce + cipher.doFinal(plaintext)).hex()
    }

    /** @throws PairingException when the box was not sealed with [key]. */
    fun open(key: ByteArray, sealed: String): ByteArray {
        val bytes = sealed.unhex()
        if (bytes.size < 12 + 16) throw PairingException("sealed data too short")
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12)) }
                .doFinal(bytes, 12, bytes.size - 12)
        } catch (e: java.security.GeneralSecurityException) {
            throw PairingException("cannot open sealed data")
        }
    }

    /** The server ID / pin: lowercase hex SHA-256 of a certificate's public key (SubjectPublicKeyInfo). */
    fun fingerprint(certificate: X509Certificate): String = MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded).hex()

    /** A random 4-digit PIN, 0000–9999. */
    fun newPin(random: SecureRandom = SecureRandom()): String = "%04d".format(random.nextInt(10_000))

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            t = hmac(prk, t + info + byteArrayOf(counter++.toByte()))
            out.write(t)
        }
        return out.toByteArray().copyOf(length)
    }

    private fun BigInteger.hex(): String = toString(16)
    private fun String.big(): BigInteger = try {
        BigInteger(this, 16)
    } catch (e: NumberFormatException) {
        throw PairingException("not a number")
    }
}

class PairingException(message: String) : Exception(message)

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

fun String.unhex(): ByteArray {
    if (length % 2 != 0 || any { it !in "0123456789abcdefABCDEF" }) throw PairingException("not hex")
    return ByteArray(length / 2) { i -> substring(2 * i, 2 * i + 2).toInt(16).toByte() }
}
