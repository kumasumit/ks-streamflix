package com.ks.streamflix.client.desktop

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DevProfileArgumentTest {
    // issue: SF-056
    @Test fun aProfileAloneIsRefusedWithAMessageAndWithAFileItIsFine() {
        assertContains(assertNotNull(devProfileNeedsPairFile(true, "dev-kid", null)), "--dev-pair")
        assertNull(devProfileNeedsPairFile(true, "dev-kid", Path.of("file.json")))
        assertNull(devProfileNeedsPairFile(true, null, null))
        assertNull(devProfileNeedsPairFile(false, "dev-kid", null), "a production client ignores the DEV argument")
    }
}
