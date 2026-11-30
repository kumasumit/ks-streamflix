package com.ks.streamflix.plugins.browserremote

import com.ks.streamflix.secrets.PlainCopy
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.server.domain.internetAddress
import com.ks.streamflix.server.http.BrowserCertificate
import com.ks.streamflix.server.http.literalAddress
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * What the certificate is for and the public port, as the owner types it: `films.example.org`,
 * `203.0.113.7:8443`, `[2400:1::5]`. A domain name (one of a dynamic DNS service too) or an
 * internet IP address; nothing is looked up.
 */
internal data class CertName(val host: String, val port: Int?) {
    /** The address when it is one, for which the authority issues short-lived certificates only. */
    val address: InetAddress? get() = literalAddress(host)

    private val written get() = if (':' in host) "[$host]" else host

    /** What a browser outside the home opens. */
    val url get() = "https://$written" + (port?.takeIf { it != 443 }?.let { ":$it" } ?: "")

    override fun toString() = if (port == null) written else "$written:$port"

    /** Whether [certificate] is for this name. */
    fun covers(certificate: X509Certificate): Boolean {
        val names = certificate.subjectAlternativeNames.orEmpty()
        val address = address
        return names.any { entry ->
            val type = entry[0] as Int
            val value = entry[1] as? String ?: return@any false
            if (address != null) type == IP_NAME && literalAddress(value) == address
            else type == DNS_NAME && value.equals(host, ignoreCase = true)
        }
    }

    companion object {
        private const val DNS_NAME = 2
        private const val IP_NAME = 7
        private val LABEL = Regex("""[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?""")
        private val BRACKETED = Regex("""\[([^\]]+)](?::([0-9]{1,5}))?""")
        /** Names that exist only inside a network: no authority certifies them. */
        private val PRIVATE_ENDINGS = listOf("local", "localhost", "lan", "home", "internal", "intranet", "home.arpa", "test", "invalid")

        fun parse(text: String): CertName? {
            val typed = text.trim().lowercase()
            BRACKETED.matchEntire(typed)?.let { m ->
                val host = m.groupValues[1]
                return if (':' in host) address(host, m.groupValues[2].ifEmpty { null }) else null
            }
            if (typed.count { it == ':' } > 1) return address(typed, null)
            val host = typed.substringBefore(':').removeSuffix(".")
            val port = if (':' in typed) typed.substringAfter(':') else null
            if (host.all { it.isDigit() || it == '.' }) return address(host, port)
            val labels = host.split('.')
            if (host.length !in 4..253 || labels.size < 2 || !labels.all(LABEL::matches) || labels.last().all(Char::isDigit)) return null
            if (PRIVATE_ENDINGS.any { host == it || host.endsWith(".$it") }) return null
            return withPort(host, port)
        }

        private fun address(host: String, port: String?): CertName? {
            val address = literalAddress(host)?.takeIf(::internetAddress) ?: return null
            return withPort(address.hostAddress, port)
        }

        private fun withPort(host: String, port: String?): CertName? {
            if (port == null) return CertName(host, null)
            val number = port.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return CertName(host, number)
        }
    }
}

/**
 * The two private keys of browser remote access, the account key at the authority and the
 * certificate's key, kept as the other secrets are (specs/secure-storage.md): files only this user
 * reads and, with [secrets], the system's secure store. The certificates themselves are public.
 */
internal class KeyStorage(private val dir: Path, private val secrets: ProtectedSecrets?) {
    // Plain key files already there are moved into the store at the start, not at the next certificate.
    init {
        listOf(ACCOUNT to "the certificate account’s key", CERTIFICATE to "the browser certificate’s key").forEach { (file, name) ->
            // One the store does not give is left as it is.
            runCatching { secret(file, name)?.read() }
        }
    }

    /** The account key, made the first time. */
    fun accountKey(): KeyPair = read(ACCOUNT, "the certificate account’s key") ?: newKey().also { write(ACCOUNT, "the certificate account’s key", it) }

    /** The saved certificate with its key, or null when there is none that fits together. */
    fun certificate(): BrowserCertificate? {
        val file = dir.resolve(CHAIN)
        if (!Files.isRegularFile(file)) return null
        val chain = runCatching {
            Files.newInputStream(file).use { stream -> CertificateFactory.getInstance("X.509").generateCertificates(stream).map { it as X509Certificate } }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val key = read(CERTIFICATE, "the browser certificate’s key") ?: return null
        // A crash between the two writes leaves a key and a chain that don't belong together.
        if (!key.public.encoded.contentEquals(chain[0].publicKey.encoded)) return null
        return BrowserCertificate(key.private, chain)
    }

    fun save(key: KeyPair, chain: List<X509Certificate>) {
        write(CERTIFICATE, "the browser certificate’s key", key)
        val encoder = Base64.getMimeEncoder(64, "\n".toByteArray())
        val pem = chain.joinToString("") { "-----BEGIN CERTIFICATE-----\n${encoder.encodeToString(it.encoded)}\n-----END CERTIFICATE-----\n" }
        ProtectedSecrets.replace(dir.resolve(CHAIN), pem.toByteArray())
    }

    private fun secret(file: String, name: String) = secrets?.secret(name, dir.resolve("$file.sealed"), plain(file))

    private fun plain(file: String): PlainCopy {
        val path = dir.resolve(file)
        return object : PlainCopy {
            override fun read() = if (Files.exists(path)) Files.readAllBytes(path) else null
            override fun write(value: ByteArray?) {
                if (value == null) Files.deleteIfExists(path) else ProtectedSecrets.replace(path, value)
            }
        }
    }

    /** Null when there is no key; fails when it is only in a secure store that does not give it. */
    private fun read(file: String, name: String): KeyPair? {
        val bytes = secret(file, name).let { if (it != null) it.read() else plain(file).read() } ?: return null
        return runCatching {
            val (private, public) = bytes.decodeToString().trim().lines().map { Base64.getDecoder().decode(it) }
            val factory = KeyFactory.getInstance("EC")
            KeyPair(factory.generatePublic(X509EncodedKeySpec(public)), factory.generatePrivate(PKCS8EncodedKeySpec(private)))
        }.getOrNull()
    }

    private fun write(file: String, name: String, key: KeyPair) {
        // The private key (PKCS #8), then the public one, each on a line.
        val bytes = listOf(key.private, key.public).joinToString("") { Base64.getEncoder().encodeToString(it.encoded) + "\n" }.toByteArray()
        secret(file, name).let { if (it != null) it.write(bytes) else plain(file).write(bytes) }
    }

    companion object {
        const val ACCOUNT = "account.key"
        const val CERTIFICATE = "certificate.key"
        const val CHAIN = "certificate.pem"

        /** Every file of this class, for backups to leave out. */
        val FILES = listOf(ACCOUNT, "$ACCOUNT.sealed", CERTIFICATE, "$CERTIFICATE.sealed", CHAIN)

        fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    }
}
