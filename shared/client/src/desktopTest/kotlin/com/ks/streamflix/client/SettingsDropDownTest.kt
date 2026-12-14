package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Profile
import com.ks.streamflix.client.settings.LanguageChoice
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.DropDownOption
import com.ks.streamflix.client.ui.LocalAppLanguage
import com.ks.streamflix.client.ui.SettingDropDown
import com.ks.streamflix.client.ui.SettingsScreen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import com.ks.utility.theme.ThemeMode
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

/**
 * Settings as drop-downs (specs/settings-page.md): each shows its value, opens on the chosen item with a check, Up and Down move, OK picks
 * and closes, Back closes unchanged, and the focus returns to the drop-down; a long list scrolls; the profile drop-down shows the names in
 * the app's language, a lock, the Kids label and, for the owner only, Manage profiles. On a TV remote (keys) and at small sizes.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class SettingsDropDownTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

    /** Settings drawn from the view model's own state, so a choice shows at once. */
    private fun ComposeUiTest.settings(vm: AppViewModel, language: String = "en", extra: (UiState) -> UiState = { it }) {
        setContent {
            val state by vm.state.collectAsState()
            CompositionLocalProvider(LocalAppLanguage provides language) {
                ProvideLanguage(language) { StreamflixTheme(isTv = true) { SettingsScreen(vm, extra(state)) } }
            }
        }
        waitForIdle()
    }

    // issue: SF-096
    @Test fun aDropDownOpensOnTheChosenItemAndOkPicksSavesAndReturnsTheFocus() = runDesktopComposeUiTest(1280, 720) {
        val vm = apps.keep(AppViewModel(TvHost(), emptyList()))
        settings(vm)
        // On a TV the page opens on the Language drop-down, which shows its value: the system's language, resolved.
        onNodeWithTag("settingLanguage").assertIsFocused().assertTextContains("System language (English)")
        onNodeWithTag("settingLanguage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("settingLanguage-0").assertIsFocused().assertIsSelected()
        onNodeWithTag("settingLanguage-1").assertIsNotSelected()
        onNodeWithTag("settingLanguage-0").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithTag("settingLanguage-1").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(LanguageChoice.English, vm.state.value.language)
        assertEquals("en", vm.host.settings.getString(SettingKeys.LANGUAGE), "remembered")
        onAllNodesWithTag("settingLanguage-0").assertCountEquals(0)
        onNodeWithTag("settingLanguage").assertIsFocused().assertTextContains("English")
        // Up moves back; the layout's list is chosen the same way.
        onNodeWithTag("settingLayout").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("settingLayout-0").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithTag("settingLayout-1").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("list", vm.host.settings.getString(SettingKeys.LAYOUT))
        onNodeWithTag("settingLayout").assertIsFocused().assertTextContains("List")
    }

    // issue: SF-096
    @Test fun backClosesTheListUnchangedAndTheFocusReturns() = runDesktopComposeUiTest(1280, 720) {
        val vm = apps.keep(AppViewModel(TvHost(), emptyList()))
        settings(vm)
        onNodeWithTag("settingTheme").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("settingTheme-0").assertIsFocused().assertIsSelected().assertTextContains("✓")
        onNodeWithTag("settingTheme-0").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithTag("settingTheme-1").assertIsFocused().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onAllNodesWithTag("settingTheme-1").assertCountEquals(0)
        assertEquals(ThemeMode.SYSTEM, vm.state.value.theme, "unchanged")
        onNodeWithTag("settingTheme").assertIsFocused().assertTextContains("System default")
        // A click opens it too; a pick applies at once.
        onNodeWithTag("settingTheme").performClick()
        waitForIdle()
        onNodeWithTag("settingTheme-2").performClick()
        waitForIdle()
        assertEquals(ThemeMode.DARK, vm.state.value.theme)
    }

    // issue: SF-096
    @Test fun aLongListScrollsAndKeepsTheFocusedItemInView() = runDesktopComposeUiTest(1280, 720) {
        var picked by mutableStateOf(0)
        setContent {
            StreamflixTheme(isTv = true) {
                SettingDropDown(picked, (0 until 12).map { DropDownOption(it, "Choice $it") }, { picked = it }, "long")
            }
        }
        onNodeWithTag("long").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("long-0").assertIsDisplayed()
        onNodeWithTag("long-11").assertIsNotDisplayed()
        repeat(11) { i ->
            onNodeWithTag("long-$i").performKeyInput { pressKey(Key.DirectionDown) }
            waitForIdle()
        }
        onNodeWithTag("long-11").assertIsFocused().assertIsDisplayed()
        onNodeWithTag("long-0").assertIsNotDisplayed()
        onNodeWithTag("long-11").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(11, picked)
        onNodeWithTag("long").assertIsFocused().assertTextContains("Choice 11")
    }

    private val owner = Profile(1, "Ravi Kumar", pin = true, owner = true, displayNames = mapOf("hi" to "रवि कुमार"))
    private val kid = Profile(2, "Kiran", kids = true, displayNames = mapOf("hi" to "किरण"))
    private val guest = Profile(3, "Guest", displayNames = mapOf("hi" to " "))

    // issue: SF-096
    @Test fun theProfileDropDownShowsHindiNamesTheLockTheKidsLabelAndNoManageForAViewer() = runDesktopComposeUiTest(1280, 800) {
        val vm = apps.keep(AppViewModel(TvHost(), emptyList()))
        settings(vm, "hi") { it.copy(profile = kid.name, activeProfile = kid, profiles = listOf(owner, kid, guest)) }
        onNodeWithTag("settingProfile").performScrollTo().assertTextContains("किरण")
        onNodeWithText("किरण के रूप में देख रहे हैं").assertIsDisplayed()
        onNodeWithTag("settingProfile").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("settingProfile-1").assertIsFocused().assertIsSelected()
        onNodeWithTag("settingProfile-0").assertTextContains("रवि कुमार").assertTextContains("🔒")
        onNodeWithTag("settingProfile-1").assertTextContains("बच्चे")
        // A blank Hindi name shows the main one.
        onNodeWithTag("settingProfile-2").assertTextContains("Guest")
        onAllNodesWithTag("settingProfile-3").assertCountEquals(0)
    }

    // issue: SF-096
    @Test fun theOwnerHasManageProfilesLastWhichSaysWhereProfilesAreManaged() = runDesktopComposeUiTest(1280, 800) {
        val vm = apps.keep(AppViewModel(TvHost(), emptyList()))
        settings(vm) { it.copy(profile = owner.name, activeProfile = owner, profiles = listOf(owner, kid)) }
        onNodeWithTag("settingProfile").performScrollTo().assertTextContains("Ravi Kumar")
        onNodeWithTag("settingProfile").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("settingProfile-2").assertTextContains("Manage profiles")
        onNodeWithTag("settingProfile-2").requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("manageProfilesOk").assertIsFocused()
        onNodeWithText("Profiles are added and changed on the server computer", substring = true).assertIsDisplayed()
        onNodeWithTag("manageProfilesOk").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onAllNodesWithTag("manageProfilesOk").assertCountEquals(0)
        onNodeWithTag("settingProfile").assertIsFocused()
    }

    // issue: SF-096
    // specs/responsive-ui.md: at the desktop minimum and a phone at text size 2, in Hindi, each label and its drop-down stay on screen.
    @Test fun labelsAndDropDownsFitAtSmallSizesAndLargeText() {
        for ((w, h, font) in listOf(Triple(480, 360, 1f), Triple(360, 640, 2f), Triple(1920, 1000, 1f))) runDesktopComposeUiTest(w, h) {
            val vm = apps.keep(AppViewModel(TvHost(), emptyList()))
            setContent {
                val state by vm.state.collectAsState()
                CompositionLocalProvider(LocalAppLanguage provides "hi", LocalDensity provides Density(1f, font)) {
                    ProvideLanguage("hi") { StreamflixTheme(isTv = false) { SettingsScreen(vm, state.copy(profile = kid.name, activeProfile = kid, profiles = listOf(owner, kid))) } }
                }
            }
            waitForIdle()
            val width = onRoot().getBoundsInRoot().right
            for (tag in listOf("settingLanguage", "settingTheme", "settingLayout", "settingProfile")) {
                val bounds = onNodeWithTag(tag).performScrollTo().assertIsDisplayed().getBoundsInRoot()
                assertTrue(bounds.right <= width && bounds.right - bounds.left >= 80.dp, "$tag at ${w}x$h font $font: $bounds")
            }
            for (label in listOf("भाषा", "थीम", "लेआउट", "प्रोफ़ाइल")) {
                val bounds = onNodeWithText(label).performScrollTo().assertIsDisplayed().getBoundsInRoot()
                assertTrue(bounds.right - bounds.left >= 24.dp, "label $label squeezed at ${w}x$h font $font: $bounds")
            }
        }
    }
}
