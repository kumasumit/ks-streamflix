package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.api.Profile
import com.ks.streamflix.client.ui.AppViewModel
import com.ks.streamflix.client.ui.HomeScreen
import com.ks.streamflix.client.ui.LocalProfileAvatar
import com.ks.streamflix.client.ui.ProfilesScreen
import com.ks.streamflix.client.ui.SettingsScreen
import com.ks.streamflix.client.ui.StreamflixTheme
import com.ks.streamflix.client.ui.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class ProfilePickerTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() { Dispatchers.resetMain(); main.close() }

    @Test fun profilePickerRendersAvatarCardsHorizontallyAndLoadsUploadedAvatarsOnly() = runDesktopComposeUiTest(1200, 800) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val requested = mutableListOf<Long>()
        val profiles = listOf(
            Profile(1, "Kumar Sumit", pin = false, avatar = "img-abcdef123456"),
            Profile(2, "Goldi", pin = true, avatar = "preset:coral"),
            Profile(3, "Asha", pin = false, avatar = null),
        )
        setContent {
            val loader: suspend (Profile) -> ImageBitmap? = { p ->
                requested += p.id
                null
            }
            CompositionLocalProvider(LocalProfileAvatar provides loader) {
                ProvideLanguage("en") {
                    StreamflixTheme(isTv = true) {
                        ProfilesScreen(vm, UiState(profiles = profiles))
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Who’s watching?").assertIsDisplayed()
        onNodeWithText("Kumar Sumit").assertIsDisplayed()
        onNodeWithText("Goldi").assertIsDisplayed()
        onNodeWithText("Asha").assertIsDisplayed()
        onNodeWithText("Locked with a PIN").assertIsDisplayed()
        // Initials shown as fallback/preset badges.
        onNodeWithText("KS").assertIsDisplayed()
        onNodeWithText("G", useUnmergedTree = true).assertExists()
        onNodeWithText("A", useUnmergedTree = true).assertExists()

        // Cards are arranged horizontally side-by-side on wide/TV screens (not stacked text rows).
        val first = onNodeWithText("Kumar Sumit", useUnmergedTree = true).getBoundsInRoot()
        val second = onNodeWithText("Goldi", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(second.left > first.right, "profile cards should sit side-by-side: first=$first second=$second")

        // Only the uploaded image profile triggers a network avatar fetch; preset & null render locally.
        assertEquals(listOf(1L), requested)
    }

    @Test fun activeProfileAvatarDisplaysOnHomeAndSettings() = runDesktopComposeUiTest(1200, 900) {
        val vm = AppViewModel(LocalNetworkHost(), emptyList())
        val active = Profile(1, "Kumar Sumit", pin = false, avatar = "preset:indigo")
        val state = UiState(serverName = "Home", profile = active.name, activeProfile = active)
        setContent {
            ProvideLanguage("en") {
                StreamflixTheme(isTv = true) {
                    HomeScreen(vm, state)
                }
            }
        }
        onNodeWithText("Profile: Kumar Sumit").assertIsDisplayed()
        onNodeWithText("KS").assertIsDisplayed()

        runDesktopComposeUiTest(900, 900) {
            setContent {
                ProvideLanguage("en") {
                    StreamflixTheme(isTv = true) {
                        SettingsScreen(vm, state)
                    }
                }
            }
            onNodeWithText("Watching as Kumar Sumit").assertIsDisplayed()
            onNodeWithText("KS").assertIsDisplayed()
        }
    }
}
