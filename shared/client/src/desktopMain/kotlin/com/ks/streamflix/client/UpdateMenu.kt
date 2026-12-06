package com.ks.streamflix.client

import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.FrameWindowScope
import com.ks.streamflix.client.plugin.AppUpdater
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_menu_check_updates
import com.ks.streamflix.client.resources.client_menu_help
import com.ks.streamflix.client.settings.resolveLanguage
import com.ks.streamflix.client.ui.AppViewModel
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.window.MenuBar

/**
 * The app menu's "Check for updates" (owner rule, 2026-12-06: a visible action on every platform; the desktop apps also have it in
 * their menu). It opens Settings, where the result is shown in the chosen language, and checks at once unless this is a DEV build.
 */
@Composable
fun FrameWindowScope.UpdateMenuBar(vm: AppViewModel, updater: AppUpdater?, language: String) {
    ProvideLanguage(language) {
        val help = stringResource(Res.string.client_menu_help)
        val check = stringResource(Res.string.client_menu_check_updates)
        MenuBar {
            Menu(help) {
                Item(check, onClick = {
                    vm.openSettingsAtUpdates()
                    if (!vm.host.isDev) updater?.checkNow()
                })
            }
        }
    }
}


/** True where the app draws its own Help menu in the window instead of a system menu bar (everything but macOS). */
val drawsOwnMenuBar: Boolean get() = !System.getProperty("os.name").orEmpty().startsWith("Mac")

/**
 * SF-049: on Windows a Swing menu bar left the window's drawing and its click positions out of line once the window was maximised at 125%
 * (the menu's height counted twice). The Help menu is drawn by Compose, inside the content, so nothing outside Compose moves it.
 */
@Composable
fun WindowsHelpMenu(vm: AppViewModel, updater: AppUpdater?, fullScreen: Boolean) {
    if (fullScreen) return
    val help = stringResource(Res.string.client_menu_help)
    val check = stringResource(Res.string.client_menu_check_updates)
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // SF-056: on Windows the first click only focused the window or the button and the menu needed a second one. It opens on the press itself
    // (the click that follows keeps it open), so one click is enough.
    val source = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    androidx.compose.runtime.LaunchedEffect(pressed) { if (pressed) open = true }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.TextButton(onClick = { open = true }, interactionSource = source) { androidx.compose.material3.Text(help) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            androidx.compose.material3.DropdownMenuItem(text = { androidx.compose.material3.Text(check) }, onClick = {
                open = false
                vm.openSettingsAtUpdates()
                if (!vm.host.isDev) updater?.checkNow()
            })
        }
    }
}
