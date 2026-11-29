package com.ks.streamflix.server.domain

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory

/**
 * Which volume (drive) a folder is on, and where a volume is mounted now, so a library folder is
 * found again when its drive letter or mount point changed (specs/plan-phase1-security.md).
 */
interface Volumes {
    /** The volume holding [folder] (a stable id) and the folder's path inside it, or null when unknown. */
    fun identify(folder: Path): Pair<String, String>?

    /** Where the volume [id] is mounted now, or null. */
    fun mountOf(id: String): Path?

    /** The places where volumes are mounted now: where a folder from another computer may be. */
    fun mounts(): List<Path> = emptyList()

    companion object {
        /** This computer's volumes: Windows volume serial numbers, macOS volume UUIDs; none elsewhere. */
        fun system(): Volumes {
            val os = System.getProperty("os.name").lowercase()
            return when {
                os.startsWith("windows") -> WindowsVolumes
                os.startsWith("mac") -> MacVolumes
                else -> None
            }
        }

        val None: Volumes = object : Volumes {
            override fun identify(folder: Path): Pair<String, String>? = null
            override fun mountOf(id: String): Path? = null
        }
    }
}

/** Windows: the volume's serial number (`volume:vsn`), and the drive letters. */
private object WindowsVolumes : Volumes {
    private fun serial(path: Path): String? = runCatching { "vsn:" + Files.getFileStore(path).getAttribute("volume:vsn") }.getOrNull()

    override fun identify(folder: Path): Pair<String, String>? {
        val root = folder.toAbsolutePath().root ?: return null
        val id = serial(root) ?: return null
        return id to root.relativize(folder.toAbsolutePath()).toString()
    }

    override fun mountOf(id: String): Path? = mounts().firstOrNull { serial(it) == id }

    override fun mounts(): List<Path> = FileSystems.getDefault().rootDirectories.toList()
}

/** macOS: the volume UUID from `diskutil`, for external drives mounted under /Volumes. */
private object MacVolumes : Volumes {
    private val volumesRoot: Path = Paths.get("/Volumes")
    private val uuid = Regex("<key>VolumeUUID</key>\\s*<string>([^<]+)</string>")

    private fun uuidOf(mount: Path): String? = runCatching {
        val process = ProcessBuilder("/usr/sbin/diskutil", "info", "-plist", mount.toString()).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return null
        }
        uuid.find(out)?.groupValues?.get(1)?.let { "uuid:$it" }
    }.getOrNull()

    override fun identify(folder: Path): Pair<String, String>? {
        val path = folder.toAbsolutePath()
        // Folders on the internal disk keep their paths; only /Volumes/<name>/… can move.
        if (!path.startsWith(volumesRoot) || path.nameCount < 2) return null
        val mount = volumesRoot.resolve(path.getName(1))
        val id = uuidOf(mount) ?: return null
        return id to mount.relativize(path).toString()
    }

    override fun mountOf(id: String): Path? = mounts().firstOrNull { uuidOf(it) == id }

    override fun mounts(): List<Path> = runCatching {
        Files.list(volumesRoot).use { s -> s.filter { it.isDirectory() }.toList() }
    }.getOrDefault(emptyList())
}
