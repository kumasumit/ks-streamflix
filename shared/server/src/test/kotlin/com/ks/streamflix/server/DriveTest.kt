package com.ks.streamflix.server

import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.server.data.Store
import com.ks.streamflix.server.domain.LibraryService
import com.ks.streamflix.server.domain.Volumes
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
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
