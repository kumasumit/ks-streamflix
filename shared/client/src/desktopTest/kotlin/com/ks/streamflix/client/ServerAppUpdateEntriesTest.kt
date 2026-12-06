package com.ks.streamflix.client

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Suite rule (owner, 2026-12-06): every app, the server app included, offers "Check for updates" in Settings and in the app menu or
 * tray on desktop. The server app's window has the Help menu and Settings; SF-048 added the tray item the laptop missed.
 */
class ServerAppUpdateEntriesTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/desktop/src/main/kotlin/com/ks/streamflix/desktop/DesktopApp.kt").exists() }
    private val app = File(root, "shared/desktop/src/main/kotlin/com/ks/streamflix/desktop/DesktopApp.kt").readText()

    // issue: SF-048
    @Test fun theServerAppsWindowMenuAndTrayAllOfferCheckForUpdates() {
        assertTrue("UpdateMenuBar(vm, updates" in app, "the window's Help menu")
        val tray = app.substringAfter("Tray(").substringBefore("val windowState")
        assertTrue("client_menu_check_updates" in tray && "openSettingsAtUpdates()" in tray && "checkNow()" in tray, "the tray's item checks and shows the result")
        assertTrue(File(root, "shared/client/src/commonMain/lang/hi.json").readText().contains("\"client.menu.checkUpdates\""), "and has its Hindi text")
    }
}
