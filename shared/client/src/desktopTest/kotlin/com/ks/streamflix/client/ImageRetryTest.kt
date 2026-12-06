package com.ks.streamflix.client

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SF-060: a card poster that failed to connect once is asked for again; the real cause stays on the error. */
class ImageRetryTest {
    private class Flaky(private val failures: Int, private val answer: HttpResponse) : HttpTransport {
        var calls = 0
        override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
            calls++
            if (calls <= failures) throw IOException("connection reset (try $calls)")
            return answer
        }
    }

    private fun client(t: HttpTransport) = StreamflixClient(t, "http://127.0.0.1:1")

    // issue: SF-060
    @Test fun aPosterThatFailedToConnectOnceArrivesOnTheSecondTry() {
        val t = Flaky(1, HttpResponse(200, byteArrayOf(1, 2, 3)))
        assertContentEquals(byteArrayOf(1, 2, 3), runBlocking { client(t).image(7, ImageKind.POSTER, 300) })
        assertEquals(2, t.calls)
    }

    // issue: SF-060
    @Test fun twoFailuresStopWithTheRealCauseOnTheError() {
        val t = Flaky(5, HttpResponse(200, ByteArray(0)))
        val e = assertFailsWith<ApiException> { runBlocking { client(t).image(7, ImageKind.POSTER, 300) } }
        assertEquals("client.error.unreachable", e.code)
        assertTrue(e.cause is IOException && e.cause!!.message!!.startsWith("connection reset"), "the cause stays: ${e.cause}")
        assertEquals(2, t.calls, "one try again, no more")
    }

    // issue: SF-060
    @Test fun aMissingPictureIsNullAndIsNotAskedForAgain() {
        val t = Flaky(0, HttpResponse(404, """{"code":"common.error.notFound"}""".toByteArray()))
        assertNull(runBlocking { client(t).image(7, ImageKind.POSTER, 300) })
        assertEquals(1, t.calls)
    }
}
