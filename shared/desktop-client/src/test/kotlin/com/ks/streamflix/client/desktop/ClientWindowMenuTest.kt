package com.ks.streamflix.client.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

/**
 * SF-049: a Swing menu bar left the maximised Windows client's drawing out of line with its clicks at 125% (found on the laptop). Off macOS
 * the window draws its Help menu in Compose, and only macOS keeps the system menu bar.
 */
class ClientWindowMenuTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/desktop-client").isDirectory }
    private val window = File(root, "shared/desktop-client/src/main/kotlin/com/ks/streamflix/client/desktop/ClientWindow.kt").readText()

    // issue: SF-049
    @Test fun offMacTheHelpMenuIsDrawnByComposeAndTheSwingBarIsMacOnly() {
        assertContains(window, "drawsOwnMenuBar")
        assertContains(window, "WindowsHelpMenu(vm, updates, screen.fullScreen)")
        val swingBar = window.indexOf("UpdateMenuBar(vm, updates, language)")
        val branch = window.indexOf("} else {", window.indexOf("drawsOwnMenuBar"))
        assertTrue(swingBar > branch && branch > window.indexOf("drawsOwnMenuBar"), "the Swing bar is only in the macOS branch")
    }
}
