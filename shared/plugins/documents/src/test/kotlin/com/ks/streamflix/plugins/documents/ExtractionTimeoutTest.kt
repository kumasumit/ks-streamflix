package com.ks.streamflix.plugins.documents

import com.ks.utility.file.FileEngineError
import com.ks.utility.file.FileResult
import com.ks.utility.file.FileType
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExtractionTimeoutTest {
    private fun workerThreadCount(): Int =
        Thread.getAllStackTraces().keys.count { it.isAlive && it.name == "streamflix-documents-read" }

    // issue: SF-098
    @Test
    fun timedOutDocumentReadCancelsCooperativelyAndUsesOneBoundedWorkerThread() {
        val temp = Files.createTempFile("sf-timeout-", ".txt")
        Files.writeString(temp, "hello")
        val started = CountDownLatch(1)
        val observedCancel = AtomicBoolean(false)
        val finished = CountDownLatch(1)
        val maxThreads = AtomicInteger(0)

        val extraction = Extraction(
            timeoutMillis = 60L,
            detect = { FileType.TXT },
            extract = { _, _, cancelled ->
                maxThreads.updateAndGet { maxOf(it, workerThreadCount()) }
                started.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (System.nanoTime() < deadline) {
                    if (cancelled()) {
                        observedCancel.set(true)
                        break
                    }
                    try {
                        Thread.sleep(5)
                    } catch (_: InterruptedException) {
                        observedCancel.set(true)
                        break
                    }
                }
                finished.countDown()
                FileResult.Failure(FileEngineError.MalformedDocument("timed out", FileType.TXT))
            },
        )
        try {
            // Trigger multiple consecutive timeouts and confirm bounded worker thread count.
            repeat(3) {
                val out = extraction.read(temp, 5L)
                assertEquals(TextState.TIMED_OUT, out.state)
            }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(finished.await(2, TimeUnit.SECONDS), "stalled parser observed cancellation and exited")
            assertTrue(observedCancel.get(), "cancellation signal reached parser")
            assertEquals(3, extraction.timedOut)
            assertTrue(maxThreads.get() <= 1, "expected at most 1 worker thread, saw ${maxThreads.get()}")
        } finally {
            extraction.close()
            Files.deleteIfExists(temp)
        }
        assertEquals(0, workerThreadCount(), "worker thread exited after close()")
    }

    /** A parser that ignores the cancel and the interrupt until [release] opens (a CPU-bound parser does the same). */
    private class Stubborn(private val release: CountDownLatch) {
        val running = AtomicInteger(0)
        fun block() {
            running.incrementAndGet()
            while (true) {
                try {
                    release.await()
                    break
                } catch (_: InterruptedException) {
                    // ignored on purpose
                }
            }
            running.decrementAndGet()
        }
    }

    // issue: SF-102
    @Test
    fun aHealthyDocumentAfterAStalledOneIsReadNotFailed() {
        val temp = Files.createTempFile("sf-stall-", ".txt")
        Files.writeString(temp, "hello")
        val release = CountDownLatch(1)
        val stubborn = Stubborn(release)
        val extraction = Extraction(
            timeoutMillis = 300L,
            graceMillis = 100L,
            detect = { FileType.TXT },
            extract = { file, _, _ ->
                if (file.fileName.toString().startsWith("sf-stall-")) stubborn.block()
                FileResult.Success("healthy text")
            },
        )
        try {
            val stalled = extraction.read(temp, 5L)
            assertEquals(TextState.TIMED_OUT, stalled.state, "the stalled document is retried later, never saved as failed")
            val healthy = Files.createTempFile("sf-ok-", ".txt")
            val out = extraction.read(healthy, 5L)
            Files.deleteIfExists(healthy)
            assertEquals(TextState.INDEXED, out.state, "the document behind a stalled one is read by a fresh worker")
            assertEquals("healthy text", out.body)
            assertEquals(1, extraction.abandoned)
        } finally {
            release.countDown()
            extraction.close()
            Files.deleteIfExists(temp)
        }
    }

    // issue: SF-102
    @Test
    fun theTimeLimitStartsWhenTheReadBeginsNotWhenItWaits() {
        val a = Files.createTempFile("sf-slow-", ".txt")
        val b = Files.createTempFile("sf-slow-", ".txt")
        val extraction = Extraction(
            timeoutMillis = 300L,
            detect = { FileType.TXT },
            extract = { file, _, _ ->
                Thread.sleep(250)
                FileResult.Success("text of ${file.fileName}")
            },
        )
        try {
            val results = (1..2).map { i -> java.util.concurrent.CompletableFuture.supplyAsync { extraction.read(if (i == 1) a else b, 5L) } }
            // The second read waits 250 ms for the worker and then runs 250 ms: more than the 300 ms limit
            // from its submission, but each read alone is inside it, so neither may time out.
            results.forEach { assertEquals(TextState.INDEXED, it.get(5, TimeUnit.SECONDS).state) }
            assertEquals(0, extraction.timedOut)
        } finally {
            extraction.close()
            Files.deleteIfExists(a)
            Files.deleteIfExists(b)
        }
    }

    // issue: SF-102
    @Test
    fun afterTheCapOfAbandonedThreadsReadingIsPausedNotLeaked() {
        val temp = Files.createTempFile("sf-stall-", ".txt")
        val release = CountDownLatch(1)
        val stubborn = Stubborn(release)
        val extraction = Extraction(
            timeoutMillis = 100L,
            graceMillis = 50L,
            maxAbandoned = 2,
            detect = { FileType.TXT },
            extract = { _, _, _ -> stubborn.block(); FileResult.Success("x") },
        )
        try {
            repeat(2) { assertEquals(TextState.TIMED_OUT, extraction.read(temp, 5L).state) }
            assertTrue(extraction.paused)
            val before = stubborn.running.get()
            assertEquals(TextState.TIMED_OUT, extraction.read(temp, 5L).state)
            assertEquals(before, stubborn.running.get(), "a paused reader starts no further parser")
        } finally {
            release.countDown()
            extraction.close()
            Files.deleteIfExists(temp)
        }
    }
}
