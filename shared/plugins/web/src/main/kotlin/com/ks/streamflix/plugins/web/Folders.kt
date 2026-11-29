package com.ks.streamflix.plugins.web

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.serialization.Serializable

@Serializable
internal data class FolderEntry(val name: String, val path: String)

/** The folders in [path]. [denied]: the server may not open it. [roots]: the drives (Windows). */
@Serializable
internal data class FolderListing(
    val path: String,
    val parent: String?,
    val folders: List<FolderEntry>,
    val denied: Boolean,
    val roots: List<String>,
)

private const val MOST = 500

/**
 * The folders inside [typed], for browsing and for suggestions while a path is typed: a folder lists
 * its folders; an unfinished name lists those of its parent that start with it; anything else starts
 * at the home folder. Hidden folders are listed only once their first dot is typed.
 */
internal fun listFolders(typed: String, home: Path = Paths.get(System.getProperty("user.home"))): FolderListing {
    val path = runCatching { Paths.get(typed.trim()).takeIf { typed.isNotBlank() && it.isAbsolute }?.normalize() }.getOrNull()
    val parent = path?.parent
    val (folder, prefix) = when {
        path == null -> home to ""
        Files.isDirectory(path) -> path to ""
        parent != null && Files.isDirectory(parent) -> parent to path.fileName.toString()
        else -> home to ""
    }
    val entries = runCatching {
        Files.newDirectoryStream(folder).use { stream ->
            stream.asSequence()
                .filter { val name = it.fileName.toString(); name.startsWith(prefix, ignoreCase = true) && (prefix.startsWith(".") || !name.startsWith(".")) }
                .filter { Files.isDirectory(it) }
                .map { FolderEntry(it.fileName.toString(), it.toString()) }
                .toList()
        }
    }
    return FolderListing(
        path = folder.toString(),
        parent = folder.parent?.toString(),
        folders = entries.getOrDefault(emptyList()).sortedBy { it.name.lowercase() }.take(MOST),
        denied = entries.isFailure,
        roots = FileSystems.getDefault().rootDirectories.map { it.toString() },
    )
}
