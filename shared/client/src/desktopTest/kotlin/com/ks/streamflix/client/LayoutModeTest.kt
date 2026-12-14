package com.ks.streamflix.client

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Library
import com.ks.streamflix.api.LibraryKind
import com.ks.streamflix.client.settings.LayoutMode
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.LibraryScreen
import com.ks.streamflix.client.ui.Screen
import com.ks.streamflix.client.ui.SeriesScreen
import com.ks.streamflix.client.ui.SettingsScreen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class LayoutModeTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val showsLibrary = Library(1, "Tv Series", LibraryKind.SHOWS, emptyList(), 0)
    private val episodes = listOf(
        Item(1, 1, ItemKind.EPISODE, "Episode One", null, "Family Kirana Store", 1, 1, 200L shl 20, "mp4"),
        Item(2, 1, ItemKind.EPISODE, "Episode Two", null, "Family Kirana Store", 1, 2, 210L shl 20, "mp4"),
        Item(3, 1, ItemKind.EPISODE, "Season Two Opener", null, "Family Kirana Store", 2, 1, 220L shl 20, "mp4"),
        Item(4, 1, ItemKind.EPISODE, "Last Stop", null, "Slow Horses", 2, 1, 600L shl 20, "mkv"),
    )

    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

    @Test fun layoutChoicePersistsAcrossRestarts() {
        val host = LocalNetworkHost()
        val first = apps.keep(AppViewModel(host, emptyList()))
        assertEquals(LayoutMode.Grid, first.state.value.layout)

        first.chooseLayout(LayoutMode.List)
        assertEquals(LayoutMode.List, first.state.value.layout)
        assertEquals("list", host.settings.getString(SettingKeys.LAYOUT))

        val reopened = apps.keep(AppViewModel(host, emptyList()))
        assertEquals(LayoutMode.List, reopened.state.value.layout)

        reopened.chooseLayout(LayoutMode.Grid)
        assertEquals(LayoutMode.Grid, reopened.state.value.layout)
        assertEquals("grid", host.settings.getString(SettingKeys.LAYOUT))
    }

    @Test fun libraryScreenSwitchesBetweenGridAndList() = runDesktopComposeUiTest(1200, 900) {
        val vm = apps.keep(AppViewModel(LocalNetworkHost(), emptyList()))
        val base = UiState(libraryItems = episodes)
        setContent {
            val vmState by vm.state.collectAsState()
            ProvideLanguage("en") {
                StreamflixTheme(isTv = true) {
                    LibraryScreen(vm, base.copy(layout = vmState.layout), Screen.LibraryPage(showsLibrary))
                }
            }
        }
        onNodeWithText("Grid").assertIsDisplayed()
        onNodeWithText("List").assertIsDisplayed()

        // Grid mode: the two series cards sit side-by-side on the same row.
        val fksGrid = onNodeWithText("Family Kirana Store", useUnmergedTree = true).getBoundsInRoot()
        val shGrid = onNodeWithText("Slow Horses", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(shGrid.left > fksGrid.right, "grid cards should sit side-by-side: fks=$fksGrid sh=$shGrid")

        // Switch to List mode: items stack vertically at the same left edge.
        onNodeWithText("List").performClick()
        waitForIdle()
        assertEquals(LayoutMode.List, vm.state.value.layout)
        val fksList = onNodeWithText("Family Kirana Store", useUnmergedTree = true).getBoundsInRoot()
        val shList = onNodeWithText("Slow Horses", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(shList.top > fksList.bottom, "list rows should stack vertically: fks=$fksList sh=$shList")
        assertTrue((shList.left - fksList.left).value in -2f..2f, "list rows should align at the same left edge")
    }

    @Test fun seriesScreenShowsEpisodesInListModeWithDetails() = runDesktopComposeUiTest(1200, 900) {
        val vm = apps.keep(AppViewModel(LocalNetworkHost(), emptyList()))
        vm.chooseLayout(LayoutMode.List)
        val state = UiState(libraryItems = episodes, layout = LayoutMode.List)
        setContent {
            ProvideLanguage("en") {
                StreamflixTheme(isTv = true) {
                    SeriesScreen(vm, state, Screen.Series(showsLibrary, "Family Kirana Store"))
                }
            }
        }
        onNodeWithText("Season 1 (2)").assertIsDisplayed()
        onNodeWithText("Season 2 (1)").assertIsDisplayed()
        onNodeWithText("S1 E1 · Episode One").assertIsDisplayed()
        onNodeWithText("MP4 · 200 MB").assertIsDisplayed()
        onNodeWithText("S1 E2 · Episode Two").assertIsDisplayed()
        onNodeWithText("MP4 · 210 MB").assertIsDisplayed()
        onNodeWithText("S2 E1 · Season Two Opener").assertDoesNotExist()
        val e1 = onNodeWithText("S1 E1 · Episode One", useUnmergedTree = true).getBoundsInRoot()
        val e2 = onNodeWithText("S1 E2 · Episode Two", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(e2.top > e1.bottom, "episodes in list mode should stack vertically: e1=$e1 e2=$e2")

        onNodeWithText("Season 2 (1)").performClick()
        waitForIdle()
        onNodeWithText("S2 E1 · Season Two Opener").assertIsDisplayed()
        onNodeWithText("S1 E1 · Episode One").assertDoesNotExist()
    }

    @Test fun settingsShowsLayoutOptionInEnglishAndHindi() = runDesktopComposeUiTest(900, 900) {
        val vm = apps.keep(AppViewModel(LocalNetworkHost(), emptyList()))
        setContent {
            val state by vm.state.collectAsState()
            ProvideLanguage("hi") {
                StreamflixTheme(isTv = true) {
                    SettingsScreen(vm, state)
                }
            }
        }
        onNodeWithText("लेआउट").assertIsDisplayed()
        // A drop-down showing its value (specs/settings-page.md); the other choice is in its list.
        onNodeWithText("ग्रिड").assertIsDisplayed()
        onNodeWithText("ग्रिड").performClick()
        waitForIdle()
        onNodeWithText("लिस्ट").assertIsDisplayed()
        onNodeWithText("लिस्ट").performClick()
        waitForIdle()
        assertEquals(LayoutMode.List, vm.state.value.layout)
    }
}
