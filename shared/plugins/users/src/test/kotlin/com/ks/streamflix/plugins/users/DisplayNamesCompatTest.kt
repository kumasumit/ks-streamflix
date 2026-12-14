package com.ks.streamflix.plugins.users

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.Profile
import com.ks.streamflix.api.UserSettings
import com.ks.streamflix.api.UserUpdate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Profiles' display names, owner and Kids mark are optional both ways (specs/settings-page.md): an older server's answer reads as no names,
 * not the owner and no Kids mark; an older app reads the new answer; an older client's update leaves the names as they are.
 */
class DisplayNamesCompatTest {
    /** The profile as an app before display names knew it. */
    @Serializable private data class OldProfile(val id: Long, val name: String, val pin: Boolean = false, val avatar: String? = null)

    /** An update as an older dashboard script or app sends it. */
    @Serializable private data class OldUserUpdate(val libraries: List<Long>? = null, val maxAge: Int? = null, val blockUnrated: Boolean = false, val password: String? = null)

    // issue: SF-096
    @Test fun theNewFieldsAreOptionalBothWays() {
        val old = ApiV1.json.decodeFromString<Profile>("""{"id":4,"name":"Asha","pin":true,"avatar":null}""")
        assertEquals(Profile(4, "Asha", pin = true), old)
        assertEquals("Asha", old.shownName("hi"))
        val now = ApiV1.json.encodeToString(Profile(4, "Asha", true, null, mapOf("hi" to "आशा"), owner = true, kids = false))
        assertEquals(OldProfile(4, "Asha", true), ApiV1.json.decodeFromString<OldProfile>(now))
        assertEquals(emptyMap(), ApiV1.json.decodeFromString<UserSettings>("""{"id":2,"name":"Kid","owner":false}""").displayNames)
        assertNull(ApiV1.json.decodeFromString<UserUpdate>(ApiV1.json.encodeToString(OldUserUpdate(maxAge = 7))).displayNames, "unchanged")
    }

    // issue: SF-096
    // The file's format: a later version reads this one; an entry is bound to its user's creation time.
    @Test fun theNamesFileFormatIsVersioned() {
        val saved = DisplayNames.Saved(names = mapOf(2L to DisplayNames.Entry(1_700_000_000_000, mapOf("hi" to "आशा"))))
        val text = ApiV1.json.encodeToString(saved)
        assertEquals("""{"version":1,"names":{"2":{"created":1700000000000,"displayNames":{"hi":"आशा"}}}}""", text)
        assertEquals(saved, ApiV1.json.decodeFromString<DisplayNames.Saved>(text))
        assertEquals(DisplayNames.Saved(), ApiV1.json.decodeFromString<DisplayNames.Saved>("{}"), "an empty file's defaults")
    }
}
