package com.ks.streamflix.server

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.domain.DomainException
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.Volumes
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** External drives (specs/plan-phase1-security.md): unavailable items, moved files, changed mount points. */
class DriveTest {
    private fun service(volumes: Volumes = Volumes.None) = LibraryService(Store.inMemory(), volumes)

    @Test
    fun `a missing drive's items become unavailable and come back, and nothing is removed`() = runBlocking {
        val drive = mediaFolder("Film.2020.mkv" to 3_000_000)
        val libraries = service()
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(drive.toString()))
        libraries.scan(library.id)
        val id = libraries.items(library.id).single().id

        val away = drive.resolveSibling(drive.fileName.toString() + "-unplugged")
        Files.move(drive, away)
        val result = libraries.scan(library.id)
        assertEquals(0, result.removed)
        assertEquals(1, result.missingFolders.size)
        assertFalse(libraries.item(id).available)

        Files.move(away, drive)
        libraries.scan(library.id)
        assertTrue(libraries.item(id).available)
        assertEquals(listOf(id), libraries.items(library.id).map { it.id })
    }

    /** macOS privacy and file permissions refuse a folder that exists: the scan says so and removes nothing. */
    @Test
    fun `a folder the server may not open is reported, and its items are kept`() = runBlocking {
        val folder = mediaFolder("Film.2020.mkv" to 3_000_000)
        val season = Files.createDirectories(folder.resolve("Show/Season 1"))
        Files.write(season.resolve("Show.S01E01.mkv"), ByteArray(1_000))
        // Permissions as on macOS and Linux; Windows keeps its own, and root opens everything.
        if ("posix" !in folder.fileSystem.supportedFileAttributeViews()) return@runBlocking
        val closed = PosixFilePermissions.fromString("---------")
        val open = PosixFilePermissions.fromString("rwx------")
        fun refused(path: Path) = runCatching { Files.newDirectoryStream(path).close() }.isFailure
        val libraries = service()
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(folder.toString()))
        assertEquals(2, libraries.scan(library.id).added)
        val real = Path.of(library.folders.single())
        try {
            // One folder inside is closed: the rest is scanned, and its item stays, unavailable.
            Files.setPosixFilePermissions(season, closed)
            if (!refused(season)) return@runBlocking
            val part = libraries.scan(library.id)
            assertEquals(0, part.removed)
            assertEquals(listOf(real.resolve("Show/Season 1").toString()), part.unreadableFolders)
            assertEquals(listOf(false, true), libraries.items(library.id).map { it.available }.sorted())
            assertEquals(part.unreadableFolders, libraries.unreadableFolders(library))

            // The library's own folder is closed: nothing is removed, and the folder is named.
            Files.setPosixFilePermissions(folder, closed)
            val all = libraries.scan(library.id)
            assertEquals(0, all.removed)
            assertEquals(listOf(real.toString()), all.unreadableFolders)
            assertTrue(libraries.items(library.id).none { it.available })
            assertEquals("library.error.noAccess", assertFailsWith<DomainException> { libraries.addLibrary("Again", LibraryKind.MOVIES, listOf(folder.toString())) }.code)
        } finally {
            Files.setPosixFilePermissions(folder, open)
            Files.setPosixFilePermissions(season, open)
        }
        assertTrue(libraries.unreadableFolders(library).isEmpty(), "allowed again: no warning, even before the next scan")
        libraries.scan(library.id)
        assertEquals(2, libraries.items(library.id).count { it.available })
    }

    @Test
    fun `a renamed or moved file keeps its item, also when the copy lands before the original is deleted`() = runBlocking {
        val folder = mediaFolder("Film.2020.mkv" to 3_000_000, "Other.2019.mkv" to 2_500_000)
        val libraries = service()
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(folder.toString()))
        libraries.scan(library.id)
        val film = libraries.items(library.id).first { it.title == "Film" }.id

        Files.createDirectories(folder.resolve("Film (2020)"))
        Files.move(folder.resolve("Film.2020.mkv"), folder.resolve("Film (2020)/Film (2020).mkv"))
        val moved = libraries.scan(library.id)
        assertEquals(0, moved.removed)
        assertEquals(0, moved.added)
        assertTrue(libraries.item(film).available)

        // Copy first (scanned as a new item), then delete the original.
        Thread.sleep(5)
        Files.copy(folder.resolve("Film (2020)/Film (2020).mkv"), folder.resolve("Copy.2020.mkv"), StandardCopyOption.COPY_ATTRIBUTES)
        libraries.scan(library.id)
        Files.delete(folder.resolve("Film (2020)/Film (2020).mkv"))
        libraries.scan(library.id)
        assertEquals("Copy", libraries.item(film).title)
        assertEquals(2, libraries.items(library.id).size)
    }

    @Test
    fun `a different file with the same size is not taken for a moved one`() = runBlocking {
        val folder = mediaFolder("A.2020.mkv" to 2_000_000)
        val libraries = service()
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(folder.toString()))
        libraries.scan(library.id)
        val a = libraries.items(library.id).single().id
        Files.delete(folder.resolve("A.2020.mkv"))
        Files.write(folder.resolve("B.2021.mkv"), ByteArray(2_000_000) { 7 })
        val result = libraries.scan(library.id)
        assertEquals(1, result.removed)
        assertEquals(1, result.added)
        assertTrue(libraries.items(library.id).none { it.id == a })
    }

    @Test
    fun `among 2000 files of one size none is taken for another`() = runBlocking {
        // All the same length: only their contents tell them apart.
        fun bytes(n: Int) = ByteArray(4096).also { java.util.Random(n.toLong()).nextBytes(it) }
        val folder = Files.createTempDirectory("sf-many")
        repeat(2000) { Files.write(folder.resolve("Film$it.2020.mkv"), bytes(it)) }
        val libraries = service()
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(folder.toString()))
        libraries.scan(library.id)
        val before = libraries.items(library.id).associate { it.title to it.id }
        assertEquals(2000, before.size)

        // Half are deleted, as many others arrive, and a quarter of the rest are moved.
        repeat(1000) { Files.delete(folder.resolve("Film$it.2020.mkv")) }
        repeat(1000) { Files.write(folder.resolve("New$it.2021.mkv"), bytes(10_000 + it)) }
        val sub = Files.createDirectories(folder.resolve("Moved"))
        for (i in 1000 until 1250) Files.move(folder.resolve("Film$i.2020.mkv"), sub.resolve("Moved$i.2020.mkv"))
        val result = libraries.scan(library.id)
        assertEquals(1000, result.removed)
        assertEquals(1000, result.added)

        val after = libraries.items(library.id).associate { it.title to it.id }
        val gone = (0 until 1000).map { before.getValue("Film$it") }.toSet()
        assertTrue(after.values.none { it in gone }, "a deleted film’s identity went to another file")
        for (i in 1000 until 1250) assertEquals(before.getValue("Film$i"), after["Moved$i"], "moved film $i")
        for (i in 1250 until 2000) assertEquals(before.getValue("Film$i"), after["Film$i"], "untouched film $i")
    }

    @Test
    fun `a folder is found again when its volume is mounted elsewhere`() = runBlocking {
        val mounts = Files.createTempDirectory("sf-mounts")
        var mountedAt: Path = Files.createDirectories(mounts.resolve("E"))
        Files.createDirectories(mountedAt.resolve("Films"))
        Files.write(mountedAt.resolve("Films/Film.2020.mkv"), ByteArray(1_500_000) { 1 })
        // A fake volume: its id stays, its mount point changes (as a drive letter does).
        val volumes = object : Volumes {
            override fun identify(folder: Path) = if (folder.startsWith(mountedAt.toRealPath())) "vol-1" to mountedAt.toRealPath().relativize(folder).toString() else null
            override fun mountOf(id: String) = if (id == "vol-1") mountedAt.toRealPath() else null
        }
        val libraries = service(volumes)
        val library = libraries.addLibrary("Films", LibraryKind.MOVIES, listOf(mountedAt.resolve("Films").toString()))
        libraries.scan(library.id)
        val id = libraries.items(library.id).single().id

        val newMount = mounts.resolve("F")
        Files.move(mountedAt, newMount)
        mountedAt = newMount
        val result = libraries.scan(library.id)
        assertEquals(0, result.removed)
        assertTrue(result.missingFolders.isEmpty(), result.missingFolders.toString())
        assertTrue(libraries.item(id).available)
        assertTrue(libraries.fileOf(id).toString().contains("/F/") || libraries.fileOf(id).toString().contains("\\F\\"))
    }
}
