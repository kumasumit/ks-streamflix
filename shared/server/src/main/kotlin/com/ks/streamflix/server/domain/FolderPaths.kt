package com.ks.streamflix.server.domain

import java.text.Normalizer

/*
 * Stored paths read as text, so those written on the other system are understood after a server moved
 * between Windows and macOS (phase 2, train C; specs/drives.md).
 */

private val windowsStart = Regex("""^([A-Za-z]:[\\/]|\\\\)""")

/** Whether [path] was written by Windows: a drive letter or a network share. */
internal fun isWindowsPath(path: String): Boolean = windowsStart.containsMatchIn(path)

/** The names between [folder] and [path], inside it, whichever system wrote them; null when it is not inside. */
internal fun namesInside(path: String, folder: String): List<String>? {
    val separators = if (isWindowsPath(folder)) charArrayOf('\\', '/') else charArrayOf('/')
    val base = folder.trimEnd(*separators)
    if (!path.startsWith(base) || path.length <= base.length + 1 || path[base.length] !in separators) return null
    return path.substring(base.length + 1).split(*separators).filter { it.isNotEmpty() }
}

/** A relative path to compare: macOS may give the same name composed differently (Unicode). */
internal fun relativeKey(names: List<String>): String = Normalizer.normalize(names.joinToString("/"), Normalizer.Form.NFC)
