package com.ks.streamflix.server

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.Volumes
import com.ks.streamflix.server.domain.fingerprintOf
import com.ks.streamflix.server.domain.namesInside
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Locate Drive" (phase 2, train C; specs/drives.md): a library folder pointed at its new place. */
class LocateDriveTest {
    private val files = listOf("Film.2020.mkv" to 2_200_000, "Show/Season 1/Show.S01E01.mkv" to 1_200_000, "Show/Season 1/Show.S01E02.mkv" to 1_300_000)

    /** A store as restored from a server on [system]: the items' paths are that system's; the files are in [now]. */
    private class Moved(val store: Store, val libraryId: Long, val old: String, val ids: List<Long>, val now: Path)

    private fun moved(old: String, separator: Char, volumePath: String? = null): Moved = runBlocking {
        val now = mediaFolder(*files.toTypedArray())
        val store = Store.inMemory()
        val (library, ids) = store.run {
            val library = addLibrary("Shows", LibraryKind.SHOWS, listOf(old))
            if (volumePath != null) setFolderVolume(library.id, old, "vsn:gone", volumePath)
            val scanned = files.filter { it.first.startsWith("Show/") }
            scanned.forEach { (name, size) ->
                val path = old + separator + name.replace('/', separator)
                insertItem(library.id, path, size.toLong(), 1, com.ks.streamflix.server.domain.NameParser.parse(name.split('/'), LibraryKind.SHOWS))
            }
            val items = items(library.id).sortedBy { it.path }
            items.zip(scanned).forEach { (item, file) -> setFingerprint(item.item.id, fingerprintOf(now.resolve(file.first))!!) }
            library to items.map { it.item.id }
        }
        Moved(store, library.id, old, ids, now)
    }

    @Test
    fun `a Windows folder and a macOS folder are found in their new place, and the items keep their IDs`() = runBlocking {
        for ((old, separator) in listOf("Q:\\Media\\Shows" to '\\', "/Volumes/Gone-sf/Shows" to '/')) {
            val m = moved(old, separator)
            val libraries = LibraryService(m.store, Volumes.None, movedServers = true)
            // Before it is located, a scan keeps every item, unavailable.
            val before = libraries.scan(m.libraryId)
            assertEquals(0, before.removed, old)
            assertEquals(listOf(false, false), libraries.items(m.libraryId).map { it.available })
            assertEquals(listOf(old), libraries.missingFolders(libraries.library(m.libraryId)))

            val match = libraries.locateFolder(m.libraryId, old, m.now.toString())
            assertTrue(match.accepted, match.toString())
            assertEquals(2, match.files)
            assertEquals(0, match.renamed)
            assertEquals(0, match.scan!!.removed)
            // The film was not in the library yet.
            assertEquals(1, match.scan!!.added)
            val items = libraries.items(m.libraryId)
            assertTrue(items.all { it.available })
            assertTrue(items.map { it.id }.containsAll(m.ids))
            assertEquals(listOf(m.now.toRealPath().toString()), libraries.library(m.libraryId).folders)
            m.ids.forEach { assertTrue(libraries.fileOf(it).startsWith(m.now.toRealPath())) }
        }
    }

    @Test
    fun `without train C a Windows folder is treated as before`() = runBlocking {
        // On Windows such a path is native, and was always understood.
        if (System.getProperty("os.name").startsWith("Windows")) return@runBlocking
        val m = moved("Q:\\Media\\Shows", '\\')
        val result = LibraryService(m.store, Volumes.None, movedServers = false, windows = false).scan(m.libraryId)
        // The behaviour of the released app, which only a server moved by hand meets.
        assertEquals(2, result.removed)
    }

    @Test
    fun `a renamed file is matched by its contents`() = runBlocking {
        val m = moved("Q:\\Shows", '\\')
        val episode = m.now.resolve("Show/Season 1/Show.S01E01.mkv")
        Files.move(episode, m.now.resolve("Show/Renamed.S01E01.mkv"))
        val libraries = LibraryService(m.store, Volumes.None, movedServers = true)
        val match = libraries.locateFolder(m.libraryId, m.old, m.now.toString())
        assertEquals(1, match.renamed)
        assertTrue(libraries.fileOf(m.ids.first()).endsWith("Renamed.S01E01.mkv"))
    }

    @Test
    fun `a folder that does not match is refused and nothing changes or goes`() = runBlocking {
        val m = moved("Q:\\Shows", '\\')
        val libraries = LibraryService(m.store, Volumes.None, movedServers = true)
        suspend fun state() = m.store.run { foldersWithVolume().filter { it.libraryId == m.libraryId } to items(m.libraryId) }
        val before = state()
        // Another folder; the same names and sizes with other contents; one file short.
        val other = mediaFolder("Else.2001.mkv" to 900_000)
        val look = mediaFolder()
        files.forEach { (name, size) ->
            Files.createDirectories(look.resolve(name).parent)
            Files.write(look.resolve(name), ByteArray(size) { 3 })
        }
        val short = mediaFolder(files[1])
        for ((folder, missing) in listOf(other to 2, look to 2, short to 1)) {
            val match = libraries.locateFolder(m.libraryId, m.old, folder.toString())
            assertFalse(match.accepted)
            assertEquals(missing, match.notFound.size, folder.toString())
            assertNull(match.scan)
            assertEquals(before, state())
        }
        assertTrue("Show/Season 1/Show.S01E02.mkv" in libraries.locateFolder(m.libraryId, m.old, short.toString()).notFound)
        // The files themselves are as they were.
        assertContentEquals(ByteArray(files[1].second) { 3 }, Files.readAllBytes(look.resolve(files[1].first)))

        suspend fun refused(from: String, to: String) = assertFailsWith<DomainException> { libraries.locateFolder(m.libraryId, from, to) }.code
        assertEquals("library.error.folder", refused(m.old, "$other/nowhere"))
        assertEquals("library.error.notFound", refused("Q:\\Other", m.now.toString()))
        libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(other.toString()))
        assertEquals("library.error.folderUsed", refused(m.old, other.toString()))
        assertEquals(before, state())
        libraries.locateFolder(m.libraryId, m.old, m.now.toString())
        assertEquals("library.error.folderPresent", refused(m.now.toRealPath().toString(), short.toString()))
    }

    @Test
    fun `the same place on a mounted volume is suggested`() = runBlocking {
        val m = moved("Q:\\Media\\Shows", '\\', volumePath = "Media\\Shows")
        val mount = Files.createTempDirectory("sf-mount")
        val there = Files.createDirectories(mount.resolve("Media/Shows"))
        val volumes = object : Volumes {
            override fun identify(folder: Path): Pair<String, String>? = null
            override fun mountOf(id: String): Path? = null
            override fun mounts() = listOf(Files.createTempDirectory("sf-empty"), mount)
        }
        val libraries = LibraryService(m.store, volumes, movedServers = true)
        assertEquals(listOf(there.toString()), libraries.suggestedFolders(m.libraryId, m.old))
    }

    @Test
    fun `stored paths of either system are read`() {
        assertEquals(listOf("a", "b.mkv"), namesInside("D:\\Films\\a\\b.mkv", "D:\\Films"))
        assertEquals(listOf("a.mkv"), namesInside("D:\\a.mkv", "D:\\"))
        assertEquals(listOf("a.mkv"), namesInside("\\\\nas\\films\\a.mkv", "\\\\nas\\films"))
        // A backslash is part of a name on macOS.
        assertEquals(listOf("a\\b.mkv"), namesInside("/m/a\\b.mkv", "/m"))
        assertNull(namesInside("/Films 2/a.mkv", "/Films"))
        assertNull(namesInside("/Films", "/Films"))
    }
}
