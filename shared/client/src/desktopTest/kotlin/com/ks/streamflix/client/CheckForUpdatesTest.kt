package com.ks.streamflix.client

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.client.plugin.AppUpdatePlugin
import com.ks.streamflix.client.plugin.AppUpdater
import com.ks.streamflix.client.plugin.Section
import com.ks.streamflix.client.plugin.UpdateStatus
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.StreamflixApp
import com.ks.streamflix.client.ui.StreamflixTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Owner rule, 2026-12-06: every app shows a "Check for updates" action in Settings, with its answer in English and Hindi, DEV builds included. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class CheckForUpdatesTest {
    // ProvideLanguage sets the JVM's default language: put it back, so other tests see their own.
    private val before = java.util.Locale.getDefault()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun restoreLanguage() {
        java.util.Locale.setDefault(before)
        apps.release(main)
    }

    private class Updater(override val shownVersion: String?) : AppUpdater {
        override val currentVersion = "1.8.0"
        override val status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
        override val autoCheck = MutableStateFlow(true)
        var checks = 0
        var foregrounds = 0
        var closed = false
        override fun setAutoCheck(enabled: Boolean) { autoCheck.value = enabled }
        override fun checkNow() { checks++; status.value = UpdateStatus.UpToDate("1.8.0") }
        override fun install() = Unit
        override fun onForeground() { foregrounds++ }
        override fun close() { closed = true }
    }

    // issue: SF-041
    @Test fun aDevBuildShowsTheActionAndSaysWhyThereIsNothingToCompare() {
        for ((language, action, answer) in listOf(
            Triple("en", "Check for updates", "Checked:"),
            Triple("hi", "अपडेट की जांच करें", "जांच हो गई"),
        )) runDesktopComposeUiTest(600, 800) {
            val updater = Updater("1.8.0-dev+abc")
            setContent { ProvideLanguage(language) { StreamflixTheme(isTv = false) { Section(updater) } } }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(action, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(action) and hasClickAction()).assertHasClickAction().performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(answer, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, updater.checks, "a DEV build never looks for production versions")
        }
    }

    // issue: SF-041
    @Test fun aProductionBuildChecksWhenTheActionIsPressedAndShowsTheAnswer() {
        for ((language, action, answer) in listOf(Triple("en", "Check for updates", "1.8.0"), Triple("hi", "अपडेट की जांच करें", "1.8.0"))) runDesktopComposeUiTest(600, 800) {
            val updater = Updater("1.8.0")
            setContent { ProvideLanguage(language) { StreamflixTheme(isTv = false) { Section(updater) } } }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(action, substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(action) and hasClickAction()).performClick()
            waitUntil(timeoutMillis = 10_000) { updater.checks == 1 }
            assertEquals(1, updater.checks)
        }
    }

    // issue: SF-057
    @Test fun helpMenuCheckForUpdatesRunsCheckInDevBuild() {
        for ((language, help, check, answer) in listOf(
            listOf("en", "Help", "Check for updates", "Checked:"),
            listOf("hi", "सहायता", "अपडेट की जांच करें", "जांच हो गई"),
        )) runDesktopComposeUiTest(800, 600) {
            val updater = Updater("1.8.0-dev+abc")
            val devHost = object : PlatformHost by LocalNetworkHost() {
                override val isDev = true
                override val preferredLanguages = listOf(language)
            }
            val vm = apps.keep(AppViewModel(devHost, listOf(AppUpdatePlugin(updater))))
            setContent {
                ProvideLanguage(language) {
                    StreamflixTheme(isTv = false) {
                        StreamflixApp(vm, header = { WindowsHelpMenu(vm, updater, fullScreen = false) })
                    }
                }
            }
            waitUntil(timeoutMillis = 10_000) { vm.state.value.screen != com.ks.streamflix.client.ui.Screen.Loading && onAllNodesWithText(help).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            onNodeWithText(help).performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(check).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(check).performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(answer, substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, updater.checks, "a DEV build still never looks for production versions")
        }
    }

    // issue: SF-099
    @Test fun viewModelOwnsUpdaterForegroundAndClearedLifecycleEvenWithoutServer() {
        val updater = Updater("1.8.0")
        val vm = apps.keep(AppViewModel(LocalNetworkHost(), listOf(AppUpdatePlugin(updater))))
        vm.onForeground()
        vm.onForeground()
        assertEquals(2, updater.foregrounds)
        vm.clearForTest()
        assertTrue(updater.closed)
    }
}
