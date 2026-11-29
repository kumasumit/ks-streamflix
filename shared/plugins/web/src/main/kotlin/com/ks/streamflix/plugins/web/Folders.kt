package com.ks.streamflix.plugins.web

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@Serializable
internal data class FolderEntry(val name: String, val path: String)

/** The folders in [path]. [denied]: the server may not open it. [roots]: the drives (Windows). [share]: [path] is on a network share. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class FolderListing(
    val path: String,
    val parent: String?,
    val folders: List<FolderEntry>,
    val denied: Boolean,
    val roots: List<String>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val share: Boolean? = null,
)

private const val MOST = 500

/**
 * The folders inside [typed], for browsing and for suggestions while a path is typed: a folder lists
 * its folders; an unfinished name lists those of its parent that start with it; anything else starts
 * at the home folder. Hidden folders are listed only once their first dot is typed.
 */
internal fun listFolders(
    typed: String,
    home: Path = Paths.get(System.getProperty("user.home")),
    /** Whether to say that a folder is on a network share (phase 2, train C). */
    shares: Boolean = false,
): FolderListing {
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
        share = if (shares && isNetworkShare(folder.toString())) true else null,
    )
}

/** The names macOS and Linux give the file systems of network shares. */
private val shareTypes = setOf("smbfs", "cifs", "smb3", "nfs", "nfs4", "afpfs", "webdav", "ftp", "sshfs", "fuse.sshfs")

/**
 * Whether [folder] is on a network share, as far as the JDK tells: on macOS (and Linux) by the file
 * system's type; on Windows only a `\\server\share` path, as a share mapped to a drive letter
 * reports the server's file system (NTFS) there.
 */
internal fun isNetworkShare(
    folder: String,
    windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
    type: (String) -> String? = { runCatching { Files.getFileStore(Paths.get(it)).type() }.getOrNull() },
): Boolean =
    if (windows) {
        // `\\?\C:\…` and `\\.\…` are this computer's own; `\\?\UNC\…` is a share.
        val local = folder.startsWith("\\\\?\\") || folder.startsWith("\\\\.\\")
        folder.startsWith("\\\\?\\UNC\\", ignoreCase = true) || (folder.startsWith("\\\\") && !local)
    } else type(folder)?.lowercase() in shareTypes
