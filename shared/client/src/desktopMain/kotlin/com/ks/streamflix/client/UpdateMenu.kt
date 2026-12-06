package com.ks.streamflix.client

import androidx.compose.runtime.Composable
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
