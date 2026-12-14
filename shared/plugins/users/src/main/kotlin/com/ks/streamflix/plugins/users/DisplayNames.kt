package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.ProfileNames
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.plugin.Core
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Profiles' names in other languages (specs/settings-page.md): `names.json` beside the plugin's other files, each entry bound to its
 * user's creation time like the pictures, so a reused ID inherits nothing. The file is new with this version: a missing file means no
 * display names, so an upgraded server needs no step and an older server never reads it. An unreadable file is set aside (never
 * overwritten) and counts as empty.
 */
internal class DisplayNames(private val core: Core, private val file: Path, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        const val FILE = "names.json"
        /** The format's version; a later format raises it and reads this one. */
        const val VERSION = 1
    }

    @Serializable
    data class Entry(val created: Long, val displayNames: Map<String, String> = emptyMap())

    @Serializable
    data class Saved(val version: Int = VERSION, val names: Map<Long, Entry> = emptyMap())

    private val lock = Mutex()
    @Volatile private var saved = Saved()

    init {
        if (file.exists()) {
            runCatching { ApiV1.json.decodeFromString<Saved>(file.readText()) }
                .onSuccess { saved = it }
                .onFailure { runCatching { Files.move(file, file.resolveSibling("${file.fileName}.broken-${clock()}")) } }
        }
    }

    /** [userId]'s display names; empty when there are none or they were an earlier user's with that ID. */
    suspend fun of(userId: Long): Map<String, String> {
        val entry = saved.names[userId] ?: return emptyMap()
        return if (entry.created == core.auth.userCreatedAt(userId)) entry.displayNames else emptyMap()
    }

    /** Sets each language in [changes] (an empty or blank name removes it); the other languages stay. */
    suspend fun set(userId: Long, changes: Map<String, String>) {
        val checked = changes.map { (language, name) -> language to clean(language, name) }
        val created = core.auth.userCreatedAt(userId) ?: throw DomainException("users.error.notFound", DomainException.Kind.NOT_FOUND)
        lock.withLock {
            var names = of(userId)
            checked.forEach { (language, name) -> names = if (name == null) names - language else names + (language to name) }
            save(saved.copy(names = if (names.isEmpty()) saved.names - userId else saved.names + (userId to Entry(created, names))))
        }
    }

    /** A removed user's names go with it. */
    suspend fun forget(userId: Long) = lock.withLock {
        if (saved.names.containsKey(userId)) save(saved.copy(names = saved.names - userId))
    }

    /** The name to keep (trimmed), or null for none; a language not offered, a control character or a name over the limit is refused. */
    fun clean(language: String, name: String): String? {
        if (language !in ProfileNames.LANGUAGES) throw DomainException("users.error.displayNameLanguage", DomainException.Kind.BAD_REQUEST)
        val trimmed = name.trim()
        if (trimmed.length > ProfileNames.MAX_LENGTH || trimmed.any { it.isISOControl() }) {
            throw DomainException("users.error.displayName", DomainException.Kind.BAD_REQUEST)
        }
        return trimmed.ifEmpty { null }
    }

    /** Written beside the file and moved over it, so it is never half written. */
    private fun save(next: Saved) {
        Files.createDirectories(file.parent)
        val part = file.resolveSibling("${file.fileName}.part")
        part.writeText(ApiV1.json.encodeToString(next.copy(version = VERSION)))
        runCatching { Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            .getOrElse { Files.move(part, file, StandardCopyOption.REPLACE_EXISTING) }
        saved = next
    }
}
