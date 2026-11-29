package com.ks.streamflix.client

import com.ks.streamflix.api.ImageKind
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.HttpResponse
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.plugin.ImageCache
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** A card scrolled away while its picture loads must not leave the card without a picture for good. */
class PosterLoadTest {
    private fun client(answer: () -> HttpResponse) = StreamflixClient(
        object : HttpTransport {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?) = answer()
        },
        "https://server",
    )

    @Test fun onlyNotFoundMeansNoPicture() = runBlocking {
        assertNull(client { HttpResponse(404, ByteArray(0)) }.image(1, ImageKind.POSTER, 240))
        assertFailsWith<ApiException> { client { HttpResponse(500, ByteArray(0)) }.image(1, ImageKind.POSTER, 240) }
        assertFailsWith<ApiException> { client { error("timed out") }.image(1, ImageKind.POSTER, 240) }
        assertFailsWith<CancellationException> { client { throw CancellationException("scrolled away") }.image(1, ImageKind.POSTER, 240) }
        Unit
    }

    @Test fun aFailedOrCancelledLoadIsAskedAgainAndNoPictureIsKept() = runBlocking {
        var asked = 0
        val key = "poster-load-test"
        assertFailsWith<CancellationException> { ImageCache.get(key) { asked++; throw CancellationException("scrolled away") } }
        assertNull(ImageCache.get(key) { asked++; null })
        assertNull(ImageCache.get(key) { asked++; null })
        assertEquals(2, asked, "the cancelled load was repeated; the answer was kept")
    }
}
