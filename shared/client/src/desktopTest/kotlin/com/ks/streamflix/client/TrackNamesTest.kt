package com.ks.streamflix.client

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackNamesTest {
    // issue: SF-002
    @Test fun languagesAreNamedAndEqualTracksNumbered() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            assertEquals(
                listOf("Hindi 1", "Hindi 2", "Chinese", "English", "Director", "xx9", ""),
                trackNames(listOf("hin" to "Site", "hin" to "Other", "chi" to "Site", "en" to "English", "und" to "Director", "xx9" to null, null to null)),
            )
        } finally {
            Locale.setDefault(before)
        }
    }
}
