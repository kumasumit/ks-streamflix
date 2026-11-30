package com.ks.streamflix.client

import com.ks.streamflix.client.plugin.KeptTracks
import com.ks.streamflix.client.plugin.TrackMemory
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackMemoryTest {
    @Test fun aPagesChoiceReadsBackAsItWasKept() {
        listOf(KeptTracks(), KeptTracks(audio = 2), KeptTracks(subtitle = "stream-5"), KeptTracks(audio = 1, subtitle = "file-0"), KeptTracks(subtitlesOff = true))
            .forEach { assertEquals(it, TrackMemory.read(TrackMemory.write(it))) }
        assertEquals(KeptTracks(), TrackMemory.read(null))
        assertEquals(KeptTracks(), TrackMemory.read("nonsense"))
    }

    @Test fun eachServerAndItemKeepsItsOwn() {
        assertEquals(3, setOf(TrackMemory.key("a", 1), TrackMemory.key("a", 2), TrackMemory.key("b", 1)).size)
    }
}
