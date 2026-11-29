package com.ks.streamflix.plugins.web

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class FoldersTest {
    private val home = Files.createTempDirectory("sf-folders").also { root ->
        listOf("Movies", "Music", "Downloads/TV Shows", ".hidden").forEach { Files.createDirectories(root.resolve(it)) }
        Files.write(root.resolve("Movie.mkv"), ByteArray(1))
    }

    private fun names(typed: String) = listFolders(typed, home).folders.map { it.name }

    @Test fun listsFoldersOnlyAndSuggestsFromAnUnfinishedName() {
        assertEquals(listOf("Downloads", "Movies", "Music"), names(""), "no typing starts at home; no files or hidden folders")
        assertEquals(listOf("Downloads", "Movies", "Music"), names(home.toString()))
        assertEquals(listOf("Movies"), names(home.resolve("mov").toString()))
        assertEquals(listOf("TV Shows"), names(home.resolve("Downloads").toString()))
        assertEquals(listOf(".hidden"), names(home.resolve(".h").toString()))
        assertEquals(home.parent.toString(), listFolders(home.toString(), home).parent)
        assertEquals(home.toString(), listFolders("relative/path", home).path)
        assertFalse(listFolders(home.toString(), home).denied)
    }
}
