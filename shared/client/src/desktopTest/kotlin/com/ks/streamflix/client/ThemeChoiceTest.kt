package com.ks.streamflix.client

import androidx.compose.runtime.Composable
import com.ks.streamflix.client.net.HttpTransport
import com.ks.streamflix.client.settings.MemorySettings
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.AppViewModel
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

/** Settings, then Appearance, then Theme (suite rule): System default, Light, Dark; applied at once and saved. */
@OptIn(ExperimentalCoroutinesApi::class)
class ThemeChoiceTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val apps = TestApps()

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    // Every view model's work is cancelled and joined before Main is reset: a view model left running on
    // Main while it is reset failed the test on Windows CI (SF-092).
    // issue: SF-092
    @AfterTest fun tearDown() = apps.release(main)

    private class Host(override val settings: SettingsStore) : PlatformHost {
        override val transport: HttpTransport = UrlConnectionTransport()
        override val preferredLanguages = listOf("en")
        override val appVersion = "test"
        override val hasPlayer = true
        override val isTv = false
        override suspend fun discover() = emptyList<FoundServer>()
        @Composable override fun Player(request: PlayRequest, onProgress: (Long, Long) -> Unit, onExit: (Long, Long) -> Unit, onFailure: (PlaybackProblem, Long) -> Boolean, onNext: (Long, com.ks.streamflix.client.playback.Viewer) -> Unit) = Unit
        override fun openExternally(url: String) = false
    }

    @Test fun startsOnSystemDefault() {
        assertEquals(ThemeMode.SYSTEM, apps.keep(AppViewModel(Host(MemorySettings()), emptyList())).state.value.theme)
    }

    @Test fun aChoiceAppliesAtOnceIsSavedAndComesBack() {
        val settings = MemorySettings()
        val vm = apps.keep(AppViewModel(Host(settings), emptyList()))
        vm.chooseTheme(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, vm.state.value.theme)
        assertEquals("dark", settings.getString(SettingKeys.THEME))
        vm.chooseTheme(ThemeMode.LIGHT)
        assertEquals("light", settings.getString(SettingKeys.THEME))
        // The next start of the app keeps it.
        assertEquals(ThemeMode.LIGHT, apps.keep(AppViewModel(Host(settings), emptyList())).state.value.theme)
        vm.chooseTheme(ThemeMode.SYSTEM)
        assertEquals("system", settings.getString(SettingKeys.THEME))
    }

    @Test fun anUnknownSavedValueCountsAsSystemDefault() {
        val settings = MemorySettings().apply { putString(SettingKeys.THEME, "sepia") }
        assertEquals(ThemeMode.SYSTEM, apps.keep(AppViewModel(Host(settings), emptyList())).state.value.theme)
    }

    @Test fun systemDefaultFollowsTheOsAndAChoiceDoesNot() {
        assertEquals(true, ThemeMode.SYSTEM.isDark(true))
        assertEquals(false, ThemeMode.SYSTEM.isDark(false))
        assertEquals(false, ThemeMode.LIGHT.isDark(true))
        assertEquals(true, ThemeMode.DARK.isDark(false))
    }
}
