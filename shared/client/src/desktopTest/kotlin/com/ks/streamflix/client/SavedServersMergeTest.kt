package com.ks.streamflix.client

import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SavedServers
import kotlin.test.Test
import kotlin.test.assertEquals

class SavedServersMergeTest {
    // issue: SF-037
    @Test fun aServerPairedAgainAtTheSameAddressWithANewIdReplacesTheOldEntry() {
        val saved = SavedServers(MemorySettings())
        saved.save("a".repeat(64), "https://192.168.1.3:8752", "Kumars-Air DEV", "ksdev-one")
        saved.save("b".repeat(64), "https://192.168.1.11:8752", "Sumit-PC DEV", "ksdev-two")
        // The Mac server got a new data folder: new ID, same address.
        val again = saved.save("c".repeat(64), "https://192.168.1.3:8752", "Kumars-Air DEV", "ksdev-three")
        assertEquals(listOf("Sumit-PC DEV", "Kumars-Air DEV"), saved.all().map { it.name })
        assertEquals("c".repeat(64), saved.current?.let { saved.get(it)?.serverId })
        assertEquals(again.key, saved.current)
    }

    // issue: SF-037
    @Test fun theSameIdAtANewAddressStaysOneEntry() {
        val saved = SavedServers(MemorySettings())
        saved.save("a".repeat(64), "https://192.168.1.3:8752", "Mac", "ksdev-one")
        saved.save("a".repeat(64), "https://192.168.1.4:8752", "Mac", "ksdev-two")
        assertEquals(1, saved.all().size)
        assertEquals(listOf("https://192.168.1.4:8752", "https://192.168.1.3:8752"), saved.all().single().addresses)
    }
}
