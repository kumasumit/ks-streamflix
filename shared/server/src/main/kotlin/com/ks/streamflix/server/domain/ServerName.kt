package com.ks.streamflix.server.domain

import java.nio.file.Files
import java.nio.file.Path

/**
 * The name phones and TVs show for this server: the one the owner typed on the dashboard, kept in
 * [file], else [computer] (the computer's own name).
 */
class ServerName(private val file: Path, private val computer: String) {
    @Volatile var current: String = runCatching { clean(Files.readString(file)) }.getOrNull() ?: computer
        private set

    /** Renames the server; an empty [name] goes back to the computer's name. */
    @Synchronized fun set(name: String) {
        val chosen = clean(name)
        if (chosen == null) Files.deleteIfExists(file) else Files.writeString(file, chosen)
        current = chosen ?: computer
    }

    private fun clean(name: String): String? =
        name.filterNot { it.isISOControl() }.trim().take(MAX_LENGTH).trim().takeIf { it.isNotEmpty() }

    companion object {
        const val MAX_LENGTH = 60
    }
}
