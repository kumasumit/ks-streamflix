package com.ks.streamflix.client.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DevPairArgumentTest {
    // issue: SF-034
    @Test fun theFileIsTakenFromTheArgumentAndNothingElse() {
        assertEquals("/tmp/dev-test-server.json", devPairFile(arrayOf("--dev-pair", "/tmp/dev-test-server.json"))?.toString())
        assertEquals("/x", devPairFile(arrayOf("--background", "--dev-pair", "/x"))?.toString())
        if (System.getenv("STREAMFLIX_DEV_PAIR") == null) {
            assertNull(devPairFile(emptyArray()))
            assertNull(devPairFile(arrayOf("--dev-pair")))
        }
    }
}
