package com.ks.streamflix.client

import com.ks.streamflix.api.AudioStream
import com.ks.streamflix.api.MediaInfo
import com.ks.streamflix.api.VideoStream
import kotlin.test.Test
import kotlin.test.assertEquals

class QualityTest {
    private fun of(width: Int, height: Int, hdr: Boolean = false, atmos: Boolean = false) = qualityLabels(
        MediaInfo(1, video = VideoStream("hevc", width, height, hdr = hdr), audio = listOf(AudioStream(1, "eac3", atmos = atmos))),
    )

    @Test fun theResolutionIsNamedByWidthOrHeight() {
        assertEquals(listOf("720p HD"), of(1280, 534))
        assertEquals(listOf("720p HD"), of(960, 720))
        assertEquals(listOf("1080p Full HD"), of(1920, 800))
        assertEquals(listOf("1080p Full HD"), of(1440, 1080))
        assertEquals(listOf("4K Ultra HD"), of(3840, 1600))
        assertEquals(listOf("SD"), of(720, 576))
    }

    @Test fun hdrAndDolbyAtmosAreNamedWhenThere() {
        assertEquals(listOf("4K Ultra HD", "HDR", "Dolby Atmos"), of(3840, 2160, hdr = true, atmos = true))
        assertEquals(emptyList(), qualityLabels(MediaInfo(1)))
    }
}
