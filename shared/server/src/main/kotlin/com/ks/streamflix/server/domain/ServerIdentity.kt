package com.ks.streamflix.server.domain

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date

/**
 * The server's long-lived identity (specs/plan-phase1-security.md): an EC P-256 key pair and a
 * self-signed certificate, made once and kept in the data folder, readable by this user only.
 * Clients pin [id], the SHA-256 of the public key, when they pair; the certificate itself is only
 * the carrier for TLS (no certificate authority, no host name).
 */
class ServerIdentity private constructor(
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
    /** For Ktor's TLS listener: a key store holding [privateKey] and [certificate] under [ALIAS]. */
    val keyStore: KeyStore,
    val keyStorePassword: CharArray,
) {
    /** The server ID: lowercase hex SHA-256 of the public key's DER (SubjectPublicKeyInfo). */
    val id: String = fingerprintOf(certificate)

    companion object {
        const val ALIAS = "streamflix"
        private const val STORE_FILE = "server.p12"
        private const val SECRET_FILE = "server.secret"

        /** The SHA-256 of a certificate's public key, as the clients pin it. */
        fun fingerprintOf(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded).joinToString("") { "%02x".format(it) }

        /** Loads the identity in [dir], or makes it the first time. */
        fun loadOrCreate(dir: Path): ServerIdentity {
            Files.createDirectories(dir)
            ownerOnly(dir, directory = true)
            val store = dir.resolve(STORE_FILE)
            val secretFile = dir.resolve(SECRET_FILE)
            if (Files.exists(store) && Files.exists(secretFile)) {
                val password = Files.readString(secretFile).trim().toCharArray()
                val ks = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(store).use { load(it, password) } }
                val key = ks.getKey(ALIAS, password) as PrivateKey
                val cert = ks.getCertificate(ALIAS) as X509Certificate
                return ServerIdentity(cert, key, ks, password)
            }
            val random = SecureRandom()
            val password = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes)).toCharArray()
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=KS StreamFlix server")
            val holder = JcaX509v3CertificateBuilder(
                name, BigInteger(128, random), Date(now - 24 * 3600_000L), Date(now + 20L * 365 * 24 * 3600_000L), name, pair.public,
            ).build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private))
            val cert = JcaX509CertificateConverter().getCertificate(holder)
            val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            ks.setKeyEntry(ALIAS, pair.private, password, arrayOf(cert))
            // The secret first, then the store: a store without its secret is never left behind.
            writeOwnerOnly(secretFile, String(password).toByteArray())
            val bytes = java.io.ByteArrayOutputStream().also { ks.store(it, password) }.toByteArray()
            writeOwnerOnly(store, bytes)
            return ServerIdentity(cert, pair.private, ks, password)
        }

        private fun writeOwnerOnly(file: Path, bytes: ByteArray) {
            val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.write(tmp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
            ownerOnly(tmp, directory = false)
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        /** POSIX: this user only. Windows: the data folder is in the user's own profile (%APPDATA%). */
        private fun ownerOnly(path: Path, directory: Boolean) {
            runCatching { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(if (directory) "rwx------" else "rw-------")) }
        }
    }
}
