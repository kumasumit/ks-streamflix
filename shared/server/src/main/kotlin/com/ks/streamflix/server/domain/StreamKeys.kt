package com.ks.streamflix.server.domain

import com.ks.streamflix.secrets.PlainCopy
import com.ks.streamflix.secrets.ProtectedSecrets
import com.ks.streamflix.secrets.SecretUnavailableException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signed stream links for players that cannot send the sign-in header (KS JaiPlayer's module, a
 * browser tab, another player): `?key=<expiry>.<holder>.<HMAC-SHA256(item, expiry, holder)>`. A link
 * belongs to one item and one holder (a paired device or a user's session), must be used within
 * 10 minutes and stays valid while it is in use; revoking the device or removing the user ends it
 * at once (specs/plan-phase1-security.md). A conversion's playlist and segments take the same kind of
 * key, made for that one conversion instead of an item ([createForConversion]). The secret is kept in
 * the data folder.
 */
class StreamKeys(
    secretFile: Path,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Keeps the secret in the system's secure store too (specs/secure-storage.md). */
    secrets: ProtectedSecrets? = null,
) {
    companion object {
        /** A link must be first used within this time, and stays valid while it is used at least this often. */
        const val LIFETIME_MILLIS = 10L * 60 * 1000
    }

    private val secret: ByteArray = if (secrets != null) {
        protectedSecret(secretFile, secrets)
    } else if (Files.exists(secretFile)) {
        Files.readAllBytes(secretFile)
    } else {
        newSecret().also { bytes ->
            Files.createDirectories(secretFile.parent)
            Files.write(secretFile, bytes)
            runCatching { Files.setPosixFilePermissions(secretFile, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")) }
        }
    }

    private fun newSecret() = ByteArray(32).also(SecureRandom()::nextBytes)

    private fun protectedSecret(file: Path, secrets: ProtectedSecrets): ByteArray {
        val protected = secrets.secret("the stream-link secret", file.resolveSibling("${file.fileName}.sealed"), object : PlainCopy {
            override fun read() = if (Files.exists(file)) Files.readAllBytes(file) else null
            override fun write(value: ByteArray?) {
                if (value == null) Files.deleteIfExists(file) else ProtectedSecrets.replace(file, value)
            }
        })
        return try {
            protected.read { it.size == 32 } ?: newSecret().also(protected::write)
        } catch (_: SecretUnavailableException) {
            // Links live for minutes: one for this run only, and the stored one is left alone.
            newSecret()
        }
    }
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    /** When each key was last used: a stream keeps its link alive; an idle one ends after [LIFETIME_MILLIS]. */
    private val lastUse = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Who a link was made for: a paired device, or a user's session on this computer. */
    sealed interface Holder {
        /** [userId]: who the device watched as, when it chooses (viewing profiles). */
        data class OfDevice(val deviceId: Long, val userId: Long? = null) : Holder
        data class OfUser(val userId: Long) : Holder
    }

    /** A key for [itemId], made for [holder], and the time by which it must first be used. */
    fun create(itemId: Long, holder: Holder): Pair<String, Long> = createFor("$itemId", holder)

    /** A key for the files of conversion [sessionId] only: it opens no item's stream, nor another conversion. */
    fun createForConversion(sessionId: String, holder: Holder): String = createFor(conversion(sessionId), holder).first

    private fun createFor(scope: String, holder: Holder): Pair<String, Long> {
        val expires = clock() + LIFETIME_MILLIS
        val who = holder.code()
        return "$expires.$who.${sign(scope, expires, who)}" to expires
    }

    /**
     * The holder of a valid [key] for [itemId], or null. The caller still checks that the holder
     * may watch (device not revoked, user not removed, the item visible to them).
     */
    fun holderOf(itemId: Long, key: String): Holder? = holderFor("$itemId", key)

    /** As [holderOf], for a key made by [createForConversion] for [sessionId]. */
    fun holderOfConversion(sessionId: String, key: String): Holder? = holderFor(conversion(sessionId), key)

    private fun conversion(sessionId: String) = "conversion/$sessionId"

    private fun holderFor(scope: String, key: String): Holder? {
        val parts = key.split('.')
        if (parts.size != 3) return null
        val expires = parts[0].toLongOrNull() ?: return null
        val who = parts[1]
        if (!MessageDigest.isEqual(sign(scope, expires, who).toByteArray(), parts[2].toByteArray())) return null
        val now = clock()
        val used = lastUse[key]
        if (now > expires && (used == null || now - used > LIFETIME_MILLIS)) {
            lastUse.remove(key)
            return null
        }
        lastUse[key] = now
        if (lastUse.size > 10_000) lastUse.entries.removeIf { now - it.value > LIFETIME_MILLIS }
        return when {
            who.startsWith("d") -> {
                val device = who.drop(1).substringBefore('p').toLongOrNull()
                val user = if ('p' in who) who.substringAfter('p').toLongOrNull() ?: return null else null
                device?.let { Holder.OfDevice(it, user) }
            }
            who.startsWith("u") -> who.drop(1).toLongOrNull()?.let { Holder.OfUser(it) }
            else -> null
        }
    }

    private fun Holder.code() = when (this) {
        is Holder.OfDevice -> "d$deviceId" + (userId?.let { "p$it" } ?: "")
        is Holder.OfUser -> "u$userId"
    }

    private fun sign(scope: String, expires: Long, who: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret, "HmacSHA256")) }
        return b64.encodeToString(mac.doFinal("$scope:$expires:$who".toByteArray()))
    }
}
