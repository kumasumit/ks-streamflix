package com.ks.streamflix.client

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackNamesTest {
    @Test fun languagesAreNamedAndEqualTracksNumbered() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            assertEquals(
                listOf("Hindi · Site (1)", "Hindi · Site (2)", "Chinese · Site", "English", "xx9", ""),
                trackNames(listOf("hin" to "Site", "hin" to "Site", "chi" to "Site", "en" to "English", "xx9" to null, null to null)),
            )
        } finally {
            Locale.setDefault(before)
        }
    }
}
