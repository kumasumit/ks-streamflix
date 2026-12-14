package com.ks.streamflix.client

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.ks.streamflix.client.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

/** SF-056 (the laptop): the Windows Help menu needed two clicks. One click opens it and shows its item. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class HelpMenuOneClickTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val apps = TestApps()
    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = apps.release(main)

    // issue: SF-056
    @Test fun oneClickOnHelpOpensTheMenu() = runDesktopComposeUiTest(800, 400) {
        val vm = apps.keep(AppViewModel(LocalNetworkHost(), emptyList()))
        setContent { ProvideLanguage("en") { androidx.compose.material3.MaterialTheme { WindowsHelpMenu(vm, null, fullScreen = false) } } }
        onNodeWithText("Help").performClick()
        waitForIdle()
        onNodeWithText("Check for updates").assertIsDisplayed()
    }
}
