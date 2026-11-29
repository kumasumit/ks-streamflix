package com.ks.streamflix.plugins.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** How an encrypted backup's payload is sealed. */
@Serializable
internal data class Encryption(val iterations: Int, val salt: String, val nonce: String, val cipher: String = CIPHER, val kdf: String = KDF) {
    companion object {
        const val CIPHER = "AES-256-GCM"
        const val KDF = "PBKDF2-HMAC-SHA256"
    }
}

/** `manifest.json`: what the file is. Never a key, token or credential. */
@Serializable
internal data class Manifest(
    val appId: String,
    val format: Int,
    val appVersion: String,
    val platform: String,
    /** `prod` or `dev`: one is never restored into the other. */
    val variant: String,
    /** Milliseconds since 1970. */
    val created: Long,
    val encrypted: Boolean,
    /** Each database's path in the data folder, with its schema version. */
    val databases: Map<String, Long>,
    /** Which server's identity an encrypted backup carries, and which copy of it this was. */
    val serverId: String? = null,
    val instance: Long = 0,
    val integrity: String = Archive.CHECKSUMS,
    val encryption: Encryption? = null,
)

/** The server's key store and its password: only ever inside an encrypted payload. */
@Serializable
internal class Identity(val keyStore: String, val password: String)

/** What a backup holds: database copies as files, settings as text, and for a move the identity. */
internal class Contents(val databases: Map<String, Path>, val settings: Map<String, String>, val identity: Identity?)

/**
 * The `.ksbackup` file (KS-Suite architecture standards): a zip of `manifest.json`, the databases
 * under `databases/`, `settings.json` and `checksums.sha256`. With a passphrase the databases,
 * settings and identity are one zip sealed with AES-256-GCM (`payload.enc`), its key from the
 * passphrase by PBKDF2; the manifest is authenticated with it.
 */
internal object Archive {
    const val APP_ID = "com.ks.streamflix"
    const val FORMAT = 1
    const val EXTENSION = ".ksbackup"
    const val CHECKSUMS = "checksums.sha256"
    private const val MANIFEST = "manifest.json"
    private const val SETTINGS = "settings.json"
    private const val IDENTITY = "identity.json"
    private const val PAYLOAD = "payload.enc"
    private const val DATABASES = "databases/"

    /** PBKDF2 rounds for a new encrypted backup. */
    const val ITERATIONS = 1_200_000
    private const val MAX_ITERATIONS = 20_000_000
    private const val MAX_ENTRIES = 64
    private const val MAX_TEXT = 16L * 1024 * 1024
    /** All of a file's contents, unpacked. */
    const val MAX_TOTAL = 2L * 1024 * 1024 * 1024
    /** An encrypted payload is checked as a whole, in memory. */
    const val MAX_ENCRYPTED = 512L * 1024 * 1024

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val random = SecureRandom()

    /** Writes [contents] to [target]; encrypted when [passphrase] is given (the identity needs one). */
    fun write(target: Path, manifest: Manifest, contents: Contents, passphrase: CharArray? = null, iterations: Int = ITERATIONS) {
        require(contents.identity == null || passphrase != null) { "The identity is only ever encrypted" }
        Files.newOutputStream(target).use { out ->
            ownerOnly(target)
            ZipOutputStream(out).use { zip ->
                val sums = StringBuilder()
                fun add(name: String, write: (OutputStream) -> Unit) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    zip.putNextEntry(ZipEntry(name))
                    write(object : OutputStream() {
                        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            digest.update(b, off, len)
                            zip.write(b, off, len)
                        }
                    })
                    zip.closeEntry()
                    sums.append(hex(digest.digest())).append("  ").append(name).append('\n')
                }
                if (passphrase == null) {
                    val bytes = json.encodeToString(manifest.copy(encrypted = false, encryption = null)).toByteArray()
                    add(MANIFEST) { it.write(bytes) }
                    entries(contents) { name, body -> add(name, body) }
                } else {
                    val salt = ByteArray(16).also(random::nextBytes)
                    val nonce = ByteArray(12).also(random::nextBytes)
                    val sealed = manifest.copy(encrypted = true, encryption = Encryption(iterations, base64(salt), base64(nonce)))
                    val header = json.encodeToString(sealed).toByteArray()
                    val payload = cipher(Cipher.ENCRYPT_MODE, passphrase, iterations, salt, nonce, header).doFinal(inner(contents))
                    add(MANIFEST) { it.write(header) }
                    add(PAYLOAD) { it.write(payload) }
                }
                zip.putNextEntry(ZipEntry(CHECKSUMS))
                zip.write(sums.toString().toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun entries(contents: Contents, add: (String, (OutputStream) -> Unit) -> Unit) {
        contents.databases.forEach { (path, file) -> add(DATABASES + path) { out -> Files.copy(file, out) } }
        add(SETTINGS) { it.write(json.encodeToString(contents.settings).toByteArray()) }
        contents.identity?.let { identity -> add(IDENTITY) { it.write(json.encodeToString(identity).toByteArray()) } }
    }

    private fun inner(contents: Contents): ByteArray {
        val bytes = ByteArrayOutputStream()
        val size = contents.databases.values.sumOf { Files.size(it) }
        if (size > MAX_ENCRYPTED - MAX_TEXT) throw BackupException("backup.error.tooLarge")
        ZipOutputStream(bytes).use { zip ->
            entries(contents) { name, body ->
                zip.putNextEntry(ZipEntry(name))
                body(zip)
                zip.closeEntry()
            }
        }
        if (bytes.size() > MAX_ENCRYPTED - 16) throw BackupException("backup.error.tooLarge")
        return bytes.toByteArray()
    }

    /** Reads [file]'s manifest alone, checking that it is this app's. */
    fun manifest(file: Path): Manifest = open(file) { zip -> manifestOf(zip).first }

    /**
     * Checks [file] and unpacks it into [into]. Only the databases and settings this build knows
     * ([databases], [settings]) are taken, each to its own path; anything else refuses the file.
     */
    fun read(file: Path, into: Path, databases: Set<String>, settings: Set<String>, passphrase: CharArray?): Pair<Manifest, Contents> = open(file) { zip ->
        val (manifest, header) = manifestOf(zip)
        verify(zip)
        val names = zip.entries().asSequence().map { it.name }.toSet() - MANIFEST - CHECKSUMS
        val unpacked = Unpacked(into, databases, settings)
        if (manifest.encrypted) {
            val seal = manifest.encryption ?: throw BackupException("backup.error.damaged")
            if (seal.cipher != Encryption.CIPHER || seal.kdf != Encryption.KDF) throw BackupException("backup.error.newer")
            if (seal.iterations !in 1..MAX_ITERATIONS || names != setOf(PAYLOAD)) throw BackupException("backup.error.damaged")
            if (passphrase == null || passphrase.isEmpty()) throw BackupException("backup.error.passphraseNeeded")
            val sealed = zip.getInputStream(zip.getEntry(PAYLOAD)).use { bounded(it, MAX_ENCRYPTED) }
            val plain = try {
                cipher(Cipher.DECRYPT_MODE, passphrase, seal.iterations, decode(seal.salt), decode(seal.nonce), header).doFinal(sealed)
            } catch (e: AEADBadTagException) {
                throw BackupException("backup.error.passphraseWrong", e)
            }
            ZipInputStream(ByteArrayInputStream(plain)).use { inner ->
                var count = 0
                while (true) {
                    val entry = inner.nextEntry ?: break
                    if (++count > MAX_ENTRIES) throw BackupException("backup.error.damaged")
                    unpacked.take(entry.name, inner, secret = true)
                }
            }
            plain.fill(0)
        } else {
            names.forEach { name -> zip.getInputStream(zip.getEntry(name)).use { unpacked.take(name, it, secret = false) } }
        }
        if (unpacked.found.keys != manifest.databases.keys || unpacked.settingsFound == null) throw BackupException("backup.error.damaged")
        manifest to Contents(unpacked.found, unpacked.settingsFound!!, unpacked.identity)
    }

    /** What has been unpacked so far. */
    private class Unpacked(private val into: Path, private val databases: Set<String>, private val settings: Set<String>) {
        val found = LinkedHashMap<String, Path>()
        var settingsFound: Map<String, String>? = null
        var identity: Identity? = null
        private var left = MAX_TOTAL

        /** [secret]: this entry came out of the encrypted payload, the only place an identity may be. */
        fun take(name: String, from: InputStream, secret: Boolean) {
            when {
                name == SETTINGS && settingsFound == null -> {
                    val read = parse<Map<String, String>>(bounded(from, MAX_TEXT))
                    if (!settings.containsAll(read.keys)) throw BackupException("backup.error.newer")
                    settingsFound = read
                }
                name == IDENTITY && secret && identity == null -> identity = parse<Identity>(bounded(from, MAX_TEXT))
                name.startsWith(DATABASES) -> {
                    val path = name.removePrefix(DATABASES)
                    // The path written to is one this build named, never one the file made up.
                    if (path !in databases) throw BackupException("backup.error.newer")
                    if (path in found) throw BackupException("backup.error.damaged")
                    val target = into.resolve(path)
                    Files.createDirectories(target.parent)
                    Files.newOutputStream(target).use { out ->
                        ownerOnly(target)
                        left -= copy(from, out, left)
                    }
                    found[path] = target
                }
                else -> throw BackupException("backup.error.damaged")
            }
        }
    }

    private fun <T> open(file: Path, block: (ZipFile) -> T): T = try {
        ZipFile(file.toFile()).use { zip ->
            val names = zip.entries().asSequence().take(MAX_ENTRIES + 1).map { it.name }.toList()
            if (names.size > MAX_ENTRIES || names.size != names.toSet().size) throw BackupException("backup.error.damaged")
            block(zip)
        }
    } catch (e: ZipException) {
        // Anything else that goes wrong (a full disk) is not the file's fault.
        throw BackupException("backup.error.damaged", e)
    } catch (e: EOFException) {
        throw BackupException("backup.error.damaged", e)
    }

    private fun manifestOf(zip: ZipFile): Pair<Manifest, ByteArray> {
        val entry = zip.getEntry(MANIFEST) ?: throw BackupException("backup.error.notBackup")
        val bytes = zip.getInputStream(entry).use { bounded(it, MAX_TEXT) }
        val manifest = try {
            json.decodeFromString<Manifest>(bytes.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw BackupException("backup.error.notBackup", e)
        }
        if (manifest.appId != APP_ID) throw BackupException("backup.error.notBackup")
        if (manifest.format > FORMAT) throw BackupException("backup.error.newer")
        return manifest to bytes
    }

    /** Every entry is listed in the checksums, once, and matches. */
    private fun verify(zip: ZipFile) {
        val list = zip.getEntry(CHECKSUMS) ?: throw BackupException("backup.error.damaged")
        val lines = zip.getInputStream(list).use { bounded(it, MAX_TEXT) }.decodeToString().lines().filter { it.isNotEmpty() }
        val sums = lines.associate { it.substringAfter("  ") to it.substringBefore("  ") }
        val names = zip.entries().asSequence().map { it.name }.toSet() - CHECKSUMS
        if (sums.size != lines.size || sums.keys != names) throw BackupException("backup.error.damaged")
        var left = MAX_TOTAL
        names.forEach { name ->
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) = digest.update(b.toByte())
                override fun write(b: ByteArray, off: Int, len: Int) = digest.update(b, off, len)
            }
            left -= zip.getInputStream(zip.getEntry(name)).use { copy(it, sink, left) }
            if (hex(digest.digest()) != sums[name]) throw BackupException("backup.error.damaged")
        }
    }

    private inline fun <reified T> parse(bytes: ByteArray): T = try {
        json.decodeFromString<T>(bytes.decodeToString())
    } catch (_: IllegalArgumentException) {
        // The parser's own message may quote the text: it is left out.
        throw BackupException("backup.error.damaged")
    }

    private fun copy(from: InputStream, to: OutputStream, limit: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = from.read(buffer)
            if (read < 0) return total
            total += read
            if (total > limit) throw BackupException("backup.error.tooLarge")
            to.write(buffer, 0, read)
        }
    }

    private fun bounded(from: InputStream, limit: Long): ByteArray = ByteArrayOutputStream().also { copy(from, it, limit) }.toByteArray()

    private fun cipher(mode: Int, passphrase: CharArray, iterations: Int, salt: ByteArray, nonce: ByteArray, authenticated: ByteArray): Cipher {
        // The same text typed on another system gives the same key.
        val normal = Normalizer.normalize(String(passphrase), Normalizer.Form.NFC).toCharArray()
        val spec = PBEKeySpec(normal, salt, iterations, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            normal.fill(' ')
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(authenticated)
            key.fill(0)
        }
    }

    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray = try {
        Base64.getDecoder().decode(text)
    } catch (e: IllegalArgumentException) {
        throw BackupException("backup.error.damaged", e)
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
