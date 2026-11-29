package com.ks.streamflix.server

import com.ks.streamflix.server.details.PictureCache
import com.ks.streamflix.server.details.PictureWork
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class PictureWorkTest {
    @Test fun theLeastRecentlyUsedPicturesAreRemovedAtTheCap() {
        val dir = Files.createTempDirectory("sf-cache")
        var now = 1_000_000_000_000L
        val cache = PictureCache(dir, maxBytes = 300) { now.also { now += 60_000 } }
        fun add(name: String) = Files.write(dir.resolve("$name.jpg"), ByteArray(100)).also(cache::added)
        val other = Files.write(dir.resolve("keep.db"), ByteArray(1000))
        val a = add("a")
        val b = add("b")
        val c = add("c")
        val changed = Files.getLastModifiedTime(a)
        cache.used(a)
        assertEquals(changed, Files.getLastModifiedTime(a), "using a picture does not change it")
        val d = add("d")
        // 400 bytes, cap 300: the two used longest ago go, down to nine tenths.
        assertEquals(listOf(true, false, false, true, true), listOf(a, b, c, d, other).map(Files::exists))
    }

    @Test fun picturesAreMadeAtLowPriorityAndHeldBackWhileSomeoneStreams() = runBlocking {
        var asked = 0
        val work = PictureWork(maxWaitMillis = 400)
        // Quiet after a few looks: the picture waited for that.
        work.busy = { ++asked < 3 }
        assertEquals(Thread.MIN_PRIORITY, work.make { Thread.currentThread().priority })
        assertTrue(asked >= 3)
        // Streaming all along: made in the end, after the longest wait.
        work.busy = { true }
        val from = System.nanoTime()
        work.make { }
        assertTrue((System.nanoTime() - from) / 1_000_000 >= 350)
        work.busy = { false }
        assertFalse(work.make { Thread.currentThread().name }.isEmpty())
    }
}
