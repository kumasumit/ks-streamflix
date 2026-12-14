package com.ks.streamflix.client.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_app_update_dev_build
import com.ks.streamflix.client.resources.client_app_update_dev_checked
import com.ks.streamflix.client.resources.client_app_update_quarantine_remains
import com.ks.streamflix.client.resources.common_app_update_allow_install
import com.ks.streamflix.client.resources.common_app_update_allow_install_button
import com.ks.streamflix.client.resources.common_app_update_auto
import com.ks.streamflix.client.resources.common_app_update_auto_hint
import com.ks.streamflix.client.resources.common_app_update_available
import com.ks.streamflix.client.resources.common_app_update_check_button
import com.ks.streamflix.client.resources.common_app_update_check_failed
import com.ks.streamflix.client.resources.common_app_update_checking
import com.ks.streamflix.client.resources.common_app_update_current
import com.ks.streamflix.client.resources.common_app_update_damaged
import com.ks.streamflix.client.resources.common_app_update_dev
import com.ks.streamflix.client.resources.common_app_update_download_failed
import com.ks.streamflix.client.resources.common_app_update_downloading
import com.ks.streamflix.client.resources.common_app_update_install_button
import com.ks.streamflix.client.resources.common_app_update_install_failed
import com.ks.streamflix.client.resources.common_app_update_no_installer
import com.ks.streamflix.client.resources.common_app_update_open_failed
import com.ks.streamflix.client.resources.common_app_update_opened_android
import com.ks.streamflix.client.resources.common_app_update_opened_mac_closes
import com.ks.streamflix.client.resources.common_app_update_opened_windows
import com.ks.streamflix.client.resources.common_app_update_installing
import com.ks.streamflix.client.resources.common_app_update_refused
import com.ks.streamflix.client.resources.common_app_update_section
import com.ks.streamflix.client.resources.common_app_update_unreadable
import com.ks.streamflix.client.resources.common_app_update_up_to_date
import com.ks.streamflix.client.ui.ChoiceButton
import com.ks.streamflix.client.ui.PillShape
import com.ks.streamflix.client.ui.focusRing
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource

/** Where a verified update was handed over, for the sentence shown. */
/** Where an update went; [MacInstalling]: the app replaces itself and opens again. */
enum class OpenedOn { Mac, Windows, Android, MacInstalling, MacQuarantined }

enum class UpdateFailure { Check, Unreadable, Download, Damaged, Open, Install, Refused }

sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data class UpToDate(val version: String) : UpdateStatus
    data class Available(val version: String, val size: Long) : UpdateStatus
    data class NoInstaller(val version: String) : UpdateStatus
    data object NeedsPermission : UpdateStatus
    data class Downloading(val version: String) : UpdateStatus
    data class Opened(val on: OpenedOn) : UpdateStatus
    data class Failed(val failure: UpdateFailure, val detail: String = "") : UpdateStatus
}

/** The app's own updates from its GitHub releases (ks-utility's app-update rules); one per platform. */
interface AppUpdater {
    val currentVersion: String
    /** The version Settings shows (a DEV build's is `X.Y.Z-dev+commit`); null for a build from source. */
    val shownVersion: String?
    val status: StateFlow<UpdateStatus>
    val autoCheck: StateFlow<Boolean>
    fun setAutoCheck(enabled: Boolean)
    fun checkNow()
    fun install()
    fun openInstallPermissionSettings() {}
    fun onForeground() {}
    fun close() {}
}

/** Plugin `app-update`: the Settings section "App updates" (version, the automatic check, check, install). */
class AppUpdatePlugin(private val updater: AppUpdater) : ClientPlugin {
    override val id = "app-update"

    override fun install(context: ClientPluginContext) {
        context.addSettingsSection { Section(updater) }
        if (updater.shownVersion != null) context.showsVersion()
        context.addForegroundListener { updater.onForeground() }
        context.addCloseListener { updater.close() }
    }
}

/** Set when Settings was opened via the desktop Help/Tray "Check for updates" menu item (SF-057). */
internal val LocalDevUpdateChecked = compositionLocalOf { false }

@Composable
internal fun Section(u: AppUpdater) {
    val status by u.status.collectAsState()
    val auto by u.autoCheck.collectAsState()
    val checkedFromMenu = LocalDevUpdateChecked.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        com.ks.streamflix.client.ui.SettingsSectionTitle(stringResource(Res.string.common_app_update_section))
        val version = u.shownVersion
        if (version == null || "-dev" in version) {
            // A DEV build (`X.Y.Z-dev+commit`) or a build from source never looks for production versions (SF-028).
            if (version != null) Text(stringResource(Res.string.common_app_update_current, version), color = muted)
            Text(stringResource(Res.string.client_app_update_dev_build), color = muted)
            // The owner's rule (2026-12-06): the action is visible on every platform; here its answer is that a DEV build has no production version to compare.
            // SF-057: Help/tray Check for updates runs the check in DEV builds as well when opening Settings.
            var checked by remember { mutableStateOf(checkedFromMenu) }
            LaunchedEffect(checkedFromMenu) { if (checkedFromMenu) checked = true }
            ChoiceButton(stringResource(Res.string.common_app_update_check_button), false) { checked = true }
            if (checked) Text(stringResource(Res.string.client_app_update_dev_checked), color = muted)
            return@Column
        }
        Text(stringResource(Res.string.common_app_update_current, version), color = muted)
        // A switch, the whole line pressable (OK on a remote).
        Row(
            Modifier.focusRing(PillShape).toggleable(value = auto, role = Role.Switch) { u.setAutoCheck(it) }.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(Res.string.common_app_update_auto))
            Switch(checked = auto, onCheckedChange = null)
        }
        Text(stringResource(Res.string.common_app_update_auto_hint), style = MaterialTheme.typography.bodySmall, color = muted)
        val line = when (val s = status) {
            UpdateStatus.Idle -> null
            UpdateStatus.Checking -> stringResource(Res.string.common_app_update_checking)
            is UpdateStatus.UpToDate -> stringResource(Res.string.common_app_update_up_to_date, s.version)
            is UpdateStatus.Available -> stringResource(Res.string.common_app_update_available, s.version)
            is UpdateStatus.NoInstaller -> stringResource(Res.string.common_app_update_no_installer, s.version)
            UpdateStatus.NeedsPermission -> stringResource(Res.string.common_app_update_allow_install)
            is UpdateStatus.Downloading -> stringResource(Res.string.common_app_update_downloading, s.version)
            is UpdateStatus.Opened -> when (s.on) {
                OpenedOn.Mac -> stringResource(Res.string.common_app_update_opened_mac_closes, "KS StreamFlix")
                OpenedOn.Windows -> stringResource(Res.string.common_app_update_opened_windows)
                OpenedOn.Android -> stringResource(Res.string.common_app_update_opened_android)
                OpenedOn.MacInstalling -> stringResource(Res.string.common_app_update_installing, "KS StreamFlix")
                OpenedOn.MacQuarantined -> stringResource(Res.string.client_app_update_quarantine_remains, "KS StreamFlix")
            }
            is UpdateStatus.Failed -> when (s.failure) {
                UpdateFailure.Check -> stringResource(Res.string.common_app_update_check_failed, s.detail)
                UpdateFailure.Unreadable -> stringResource(Res.string.common_app_update_unreadable)
                UpdateFailure.Download -> stringResource(Res.string.common_app_update_download_failed, s.detail)
                UpdateFailure.Damaged -> stringResource(Res.string.common_app_update_damaged)
                UpdateFailure.Open -> stringResource(Res.string.common_app_update_open_failed, s.detail)
                UpdateFailure.Install -> stringResource(Res.string.common_app_update_install_failed, s.detail)
                UpdateFailure.Refused -> stringResource(Res.string.common_app_update_refused)
            }
        }
        line?.let { Text(it, color = muted) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceButton(stringResource(Res.string.common_app_update_check_button), false) { u.checkNow() }
            val s = status
            if (s is UpdateStatus.Available) {
                ChoiceButton(stringResource(Res.string.common_app_update_install_button, formatMb(s.size)), true) { u.install() }
            }
            if (s == UpdateStatus.NeedsPermission) {
                ChoiceButton(stringResource(Res.string.common_app_update_allow_install_button), true) { u.openInstallPermissionSettings() }
            }
        }
    }
}

private fun formatMb(bytes: Long) = "${(bytes * 10 / 1_048_576) / 10.0} MB"
