package com.ks.streamflix.server

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.Volumes
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Real volumes, as macOS mounts them, from disk images (specs/drives.md): unplug, replug, another
 * mount point, and "Locate Drive" onto a copy. macOS only; elsewhere, and where `hdiutil` may not
 * mount, the tests do nothing. Real drives are checked by hand.
 */
class DiskImageDriveTest {
    private val work: Path = Files.createTempDirectory("sf-dmg")
    private val mounted = mutableSetOf<Path>()
    private val name = "SF" + Random.nextInt(100_000, 999_999)

    private fun run(vararg command: String): Boolean = runCatching {
        val process = ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(work.resolve("hdiutil.log").toFile()).start()
        process.waitFor(60, TimeUnit.SECONDS).also { if (!it) process.destroyForcibly() } && process.exitValue() == 0
    }.getOrDefault(false)

    private fun image(file: String, volume: String, system: String): Path? = work.resolve("$file.dmg").takeIf {
        run("/usr/bin/hdiutil", "create", "-quiet", "-size", "24m", "-fs", system, "-volname", volume, it.toString())
    }

    private fun attach(image: Path, mount: Path): Boolean =
        run("/usr/bin/hdiutil", "attach", "-quiet", "-nobrowse", "-mountpoint", mount.toString(), image.toString()).also {
            if (!it) return@also
            mounted.add(mount)
            // Asks Spotlight to leave the volume alone: its indexing keeps a volume busy.
            runCatching { Files.createFile(mount.resolve(".metadata_never_index")) }
        }

    /** Whether the system still lists a volume at [mount]: what hdiutil answers is not always that. */
    private fun isMounted(mount: Path): Boolean {
        val real = runCatching { mount.toRealPath().toString() }.getOrDefault(mount.toString())
        val list = ProcessBuilder("/sbin/mount").redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        return list.lineSequence().any { " on $real (" in it || " on $mount (" in it }
    }

    private fun detach(mount: Path) {
        // Something on a busy machine (Spotlight, a scanner) may hold the volume for a moment.
        val said = StringBuilder()
        val detached = (1..DETACH_TRIES).any { attempt ->
            if (attempt > 1) Thread.sleep(2_000)
            for (command in listOf(
                listOf("/usr/bin/hdiutil", "detach", mount.toString()),
                listOf("/usr/bin/hdiutil", "detach", "-force", mount.toString()),
                // Ejecting the whole disk image, where detaching its mount point is refused.
                listOf("/usr/sbin/diskutil", "eject", mount.toString()),
            )) {
                if (!isMounted(mount)) break
                run(*command.toTypedArray())
                if (attempt == DETACH_TRIES) said.appendLine(runCatching { Files.readString(work.resolve("hdiutil.log")) }.getOrDefault(""))
            }
            !isMounted(mount)
        }
        check(detached) { "$mount stays mounted: $said" }
        mounted.remove(mount)
    }

    private fun withImages(test: suspend () -> Unit) {
        if (!System.getProperty("os.name").startsWith("Mac")) return
        try {
            runBlocking { test() }
        } finally {
            mounted.toList().forEach(::detach)
            work.toFile().deleteRecursively()
        }
    }

    private fun film(folder: Path) {
        Files.createDirectories(folder)
        Files.write(folder.resolve("Film.2020.mkv"), Random(1).nextBytes(1_500_000))
    }

    private fun unavailable(reason: String) = println("Disk image test not run: $reason")

    private companion object {
        const val DETACH_TRIES = 10
    }

    @Test
    fun `a drive unplugged, plugged in again and mounted elsewhere keeps its items`() = withImages {
        for (system in listOf("HFS+", "ExFAT")) {
            val volume = "$name-${system.take(1)}"
            val image = image(volume, volume, system) ?: return@withImages unavailable("no $system image")
            val first = Path.of("/Volumes/$volume")
            if (!attach(image, first)) return@withImages unavailable("cannot mount")
            film(first.resolve("Films"))
            if (Volumes.system().identify(first.resolve("Films")) == null) return@withImages unavailable("no volume ID for $system")
            val libraries = LibraryService(Store.inMemory())
            val library = libraries.addLibrary("Films $system", LibraryKind.MOVIES, listOf(first.resolve("Films").toString()))
            assertEquals(1, libraries.scan(library.id).added)
            val id = libraries.items(library.id).single().id

            detach(first)
            val gone = libraries.scan(library.id)
            assertEquals(0, gone.removed)
            assertEquals(1, gone.missingFolders.size)
            assertEquals(false, libraries.item(id).available)

            assertTrue(attach(image, first))
            assertEquals(0, libraries.scan(library.id).removed)
            assertTrue(libraries.item(id).available)

            // Plugged in again where macOS gives it another name.
            detach(first)
            val second = Path.of("/Volumes/$volume 1")
            assertTrue(attach(image, second))
            val moved = libraries.scan(library.id)
            assertEquals(0, moved.removed)
            assertEquals(0, moved.added)
            assertTrue(moved.missingFolders.isEmpty(), moved.toString())
            assertEquals(listOf(id), libraries.items(library.id).map { it.id })
            assertContains(libraries.fileOf(id).toString(), "$volume 1/Films")
            detach(second)
        }
    }

    @Test
    fun `a copy on another drive is suggested and located`() = withImages {
        val old = image("old", "$name-o", "HFS+") ?: return@withImages unavailable("no image")
        val new = image("new", "$name-n", "ExFAT") ?: return@withImages unavailable("no image")
        val from = Path.of("/Volumes/$name-o")
        val to = Path.of("/Volumes/$name-n")
        if (!attach(old, from) || !attach(new, to)) return@withImages unavailable("cannot mount")
        film(from.resolve("Films"))
        film(to.resolve("Films"))
        val libraries = LibraryService(Store.inMemory(), movedServers = true)
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(from.resolve("Films").toString()))
        libraries.scan(library.id)
        val id = libraries.items(library.id).single().id
        val folder = libraries.library(library.id).folders.single()
        detach(from)
        libraries.scan(library.id)

        val suggested = libraries.suggestedFolders(library.id, folder)
        assertTrue(to.resolve("Films").toString() in suggested, suggested.toString())
        assertTrue(libraries.locateFolder(library.id, folder, to.resolve("Films").toString()).accepted)
        assertTrue(libraries.item(id).available)
        // The old drive back again does not take the library back: it was pointed elsewhere.
        assertTrue(attach(old, from))
        libraries.scan(library.id)
        assertContains(libraries.fileOf(id).toString(), "$name-n")
    }
}
