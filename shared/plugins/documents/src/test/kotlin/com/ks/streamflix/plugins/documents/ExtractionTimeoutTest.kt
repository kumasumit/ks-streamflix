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
                assertEquals(TextState.FAILED, out.state)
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
}
