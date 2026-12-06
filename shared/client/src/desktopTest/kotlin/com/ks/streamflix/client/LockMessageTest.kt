package com.ks.streamflix.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** A locked profile's message says for how long (the server locks for 5 minutes at least, doubling up to an hour), in both languages. */
class LockMessageTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/api/lang/en.json").exists() }

    // issue: SF-050
    @Test fun theLockedMessageNamesTheTime() {
        val en = File(root, "shared/api/lang/en.json").readText().lines().first { "\"profiles.error.locked\"" in it }
        val hi = File(root, "shared/api/lang/hi.json").readText().lines().first { "\"profiles.error.locked\"" in it }
        assertTrue("5 minutes" in en && "1 hour" in en, en)
        assertTrue("5 मिनट" in hi && "1 घंटा" in hi, hi)
        val server = File(root, "shared/plugins/users/src/main/kotlin/com/ks/streamflix/plugins/users/Profiles.kt").readText()
        assertTrue("LOCK_MILLIS = 5L * 60 * 1000" in server && "LONGEST_LOCK_MILLIS = 60L * 60 * 1000" in server, "the message and the server agree")
    }
}
