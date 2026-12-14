package com.ks.streamflix.client

import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.RotationChoices
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.utility.playbackui.rotation.ScreenRotation
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Settings, Playback, Screen rotation: the phone player's turning (owner, 2026-12-14). */
class ScreenRotationSettingTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/client/src/commonMain/lang/en.json").exists() }

    @Test fun theChoicesAreKsUtilitysAndFollowThePhoneIsTheDefault() {
        assertEquals(ScreenRotation.entries.map { it.id }, RotationChoices.ALL)
        assertEquals(ScreenRotation.FollowPhone.id, RotationChoices.FOLLOW)
        assertEquals(RotationChoices.FOLLOW, RotationChoices.of(null))
        assertEquals(RotationChoices.FOLLOW, RotationChoices.of("sideways-forever"))
        assertEquals(ScreenRotation.FollowPhone, ScreenRotation.fromId(RotationChoices.of(null)))
    }

    @Test fun theChoiceIsRememberedAndRead() {
        val settings = MemorySettings()
        assertEquals(RotationChoices.FOLLOW, RotationChoices.of(settings.getString(SettingKeys.SCREEN_ROTATION)))
        for (id in RotationChoices.ALL) {
            settings.putString(SettingKeys.SCREEN_ROTATION, id)
            assertEquals(id, RotationChoices.of(settings.getString(SettingKeys.SCREEN_ROTATION)))
            assertEquals(id, ScreenRotation.fromId(settings.getString(SettingKeys.SCREEN_ROTATION)).id)
        }
    }

    @Test fun everyTextIsThereInEnglishAndHindi() {
        fun texts(lang: String) = File(root, "shared/client/src/commonMain/lang/$lang.json").readLines()
            .mapNotNull { Regex("\"(client\\.settings\\.(?:playback|rotation\\.\\w+))\": \"(.+)\",?").matchEntire(it.trim()) }
            .associate { it.groupValues[1] to it.groupValues[2] }
        val en = texts("en")
        val hi = texts("hi")
        val keys = listOf("playback", "rotation.title", "rotation.follow", "rotation.landscape", "rotation.upright", "rotation.hint").map { "client.settings.$it" }
        for (key in keys) {
            assertTrue(en[key].orEmpty().isNotBlank(), "English $key")
            assertTrue(hi[key].orEmpty().isNotBlank(), "Hindi $key")
            assertNotEquals(en[key], hi[key], "$key is translated")
        }
        assertTrue("auto-rotate" in en.getValue("client.settings.rotation.hint") && "rotate button still works" in en.getValue("client.settings.rotation.hint"))
        // The shared player's own button names (ks-utility) are there in both languages.
        val player = File(root, "ks-utility/kotlin/playback-ui/lang")
        for (lang in listOf("en", "hi")) {
            val text = File(player, "$lang.json").readText()
            for (key in listOf("player.rotate", "player.rotationLock", "player.rotationUnlock")) assertTrue("\"$key\"" in text, "$lang $key")
        }
    }
}
