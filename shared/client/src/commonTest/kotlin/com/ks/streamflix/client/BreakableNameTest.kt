package com.ks.streamflix.client

import kotlin.test.Test
import kotlin.test.assertEquals

class BreakableNameTest {
    // issue: SF-021
    @Test fun breaksOnlyAfterDotsUnderscoresAndHyphens() {
        assertEquals("The.​Gilded.​Age", breakableName("The.Gilded.Age"))
        assertEquals("alac_​file_​name", breakableName("alac_file_name"))
        assertEquals("chained-​seekheads", breakableName("chained-seekheads"))
    }

    // issue: SF-021
    @Test fun addsNothingAtTheEndOrToPlainNames() {
        assertEquals("film", breakableName("film"))
        assertEquals("film.", breakableName("film."))
        assertEquals("", breakableName(""))
    }
}
