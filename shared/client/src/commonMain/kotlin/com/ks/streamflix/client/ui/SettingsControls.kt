package com.ks.streamflix.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.Profile
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_profiles_kids
import com.ks.streamflix.client.resources.client_profiles_locked
import com.ks.streamflix.client.resources.client_profiles_manage
import com.ks.streamflix.client.resources.client_profiles_manage_help
import com.ks.streamflix.client.resources.client_settings_off
import com.ks.streamflix.client.resources.client_settings_on
import com.ks.streamflix.client.resources.client_settings_profile
import com.ks.streamflix.client.resources.common_ok
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The app's language now (`en` or `hi`): names given per language, such as a profile's display name, follow it. */
val LocalAppLanguage = staticCompositionLocalOf { "en" }

/** One choice of a [SettingDropDown]; [action]: does something instead of being a value (never shows the check), such as "Manage profiles". */
internal class DropDownOption<T>(
    val value: T,
    val label: String,
    val leading: (@Composable () -> Unit)? = null,
    val trailing: (@Composable () -> Unit)? = null,
    val action: Boolean = false,
)

/** About six items show at once; a longer list scrolls (specs/settings-page.md). */
private const val VISIBLE_ITEMS = 6.5f
private val ITEM_HEIGHT = 48.dp

/** A section of Settings: Appearance, Server and profile, Playback, App updates. */
@Composable
internal fun SettingsSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
}

/**
 * A row of Settings: its label on the left and its control on the right. In a narrow window or at a large text size the control goes
 * under the label, so neither is squeezed or cut off.
 */
@Composable
internal fun SettingRow(label: String, control: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 440.dp * maxOf(1f, LocalDensity.current.fontScale)
        val controlMax = maxWidth * 0.6f
        if (wide) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Box(Modifier.widthIn(max = controlMax)) { control() }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                control()
            }
        }
    }
}

/**
 * A choice of Settings as a drop-down showing its current value (specs/settings-page.md). OK or a click opens it with the focus on the
 * chosen item, which has a check; Up and Down move; OK picks and closes; Back or Escape closes it unchanged. Either way the focus returns
 * to the drop-down. A list longer than about six items scrolls. [tag]: the drop-down's test tag; its items are `<tag>-<index>`.
 */
@Composable
internal fun <T> SettingDropDown(
    current: T,
    options: List<DropDownOption<T>>,
    onPick: (T) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    focus: FocusRequester = remember { FocusRequester() },
) {
    var open by remember { mutableStateOf(false) }
    var closings by remember { mutableIntStateOf(0) }
    val chosen = options.indexOfFirst { !it.action && it.value == current }
    val shown = options.getOrNull(chosen)
    fun close() {
        if (!open) return
        open = false
        closings++
    }
    Box(modifier) {
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.focusRequester(focus).focusRing(PillShape).testTag(tag).semantics {
                role = Role.DropdownList
                stateDescription = shown?.label.orEmpty()
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                shown?.leading?.invoke()
                Text(shown?.label.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text("▾")
            }
        }
        val fontScale = maxOf(1f, LocalDensity.current.fontScale)
        val requesters = remember(options.size) { List(options.size) { FocusRequester() } }
        var focused by remember { mutableIntStateOf(0) }
        DropdownMenu(
            expanded = open,
            onDismissRequest = ::close,
            modifier = Modifier.heightIn(max = ITEM_HEIGHT * VISIBLE_ITEMS * fontScale).onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionDown -> { requesters.getOrNull(focused + 1)?.let { runCatching { it.requestFocus() } }; true }
                    Key.DirectionUp -> { requesters.getOrNull(focused - 1)?.let { runCatching { it.requestFocus() } }; true }
                    Key.Escape, Key.Back -> { close(); true }
                    else -> false
                }
            },
        ) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem(
                    text = { Text(option.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        close()
                        if (option.action || i != chosen) onPick(option.value)
                    },
                    leadingIcon = option.leading,
                    trailingIcon = if (option.trailing == null && i != chosen) null else {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                option.trailing?.invoke()
                                if (i == chosen) Text("✓", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    },
                    modifier = Modifier.focusRequester(requesters[i]).onFocusChanged { if (it.isFocused) focused = i }
                        .testTag("$tag-$i").semantics { selected = i == chosen },
                )
            }
            // The focus starts on the chosen item (the list is in a popup that is there a frame later).
            LaunchedEffect(Unit) { focusWhenPlaced(requesters[chosen.coerceAtLeast(0)]) }
        }
    }
    LaunchedEffect(closings) { if (closings > 0) runCatching { focus.requestFocus() } }
}

/** On or Off, as a drop-down (Skip intros, Next episode automatically). */
@Composable
internal fun OnOffDropDown(on: Boolean, tag: String, onPick: (Boolean) -> Unit) {
    SettingDropDown(
        on,
        listOf(
            DropDownOption(true, stringResource(Res.string.client_settings_on)),
            DropDownOption(false, stringResource(Res.string.client_settings_off)),
        ),
        onPick, tag,
    )
}

/** A row of Settings that is On or Off, remembered by [save]. */
@Composable
internal fun OnOffSetting(label: StringResource, value: Boolean, tag: String, save: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(value) }
    SettingRow(stringResource(label)) { OnOffDropDown(on, tag) { on = it; save(it) } }
}

private const val MANAGE_PROFILES = Long.MIN_VALUE

/**
 * Settings' profile drop-down (specs/settings-page.md): each profile with its picture or coloured initial and its shown name, a lock for
 * a PIN and a Kids label; for the owner, "Manage profiles" last, which says where profiles are managed (on the server computer).
 */
@Composable
internal fun ProfileDropDown(vm: AppViewModel, state: UiState) {
    val active = state.activeProfile ?: return
    val language = LocalAppLanguage.current
    val profiles = state.profiles.ifEmpty { listOf(active) }
    val focus = remember { FocusRequester() }
    var manage by remember { mutableStateOf(false) }
    val options = profiles.map { p ->
        DropDownOption(p.id, p.shownName(language), leading = { ProfileAvatar(p, 28.dp) }, trailing = if (p.pin || p.kids) ({ ProfileMarks(p) }) else null)
    } + if (active.owner) listOf(DropDownOption(MANAGE_PROFILES, stringResource(Res.string.client_profiles_manage), action = true)) else emptyList()
    SettingRow(stringResource(Res.string.client_settings_profile)) {
        SettingDropDown(active.id, options, { id ->
            if (id == MANAGE_PROFILES) manage = true else profiles.firstOrNull { it.id == id }?.let(vm::chooseProfileInSettings)
        }, "settingProfile", focus = focus)
    }
    if (manage) ManageProfilesDialog {
        manage = false
        runCatching { focus.requestFocus() }
    }
}

/** A lock for a profile with a PIN, a Kids label for a kids profile. */
@Composable
private fun ProfileMarks(profile: Profile) {
    if (profile.pin) {
        val locked = stringResource(Res.string.client_profiles_locked)
        Text("🔒", style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { stateDescription = locked })
    }
    if (profile.kids) {
        Text(
            stringResource(Res.string.client_profiles_kids), style = MaterialTheme.typography.labelMedium, maxLines = 1,
            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, PillShape)
                .background(MaterialTheme.colorScheme.surfaceVariant, PillShape).padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** Profiles are added and changed only on the server computer (specs/viewing-profiles.md): this says where. */
@Composable
private fun ManageProfilesDialog(close: () -> Unit) {
    val ok = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(onClick = close, modifier = Modifier.focusRequester(ok).focusRing(PillShape).testTag("manageProfilesOk")) {
                Text(stringResource(Res.string.common_ok))
            }
        },
        title = { Text(stringResource(Res.string.client_profiles_manage)) },
        text = { Text(stringResource(Res.string.client_profiles_manage_help)) },
    )
    LaunchedEffect(Unit) { focusWhenPlaced(ok) }
}

/** Focuses [requester] once what it is attached to is placed (a popup, or a row that measures its width first), trying for a few frames. */
internal suspend fun focusWhenPlaced(requester: FocusRequester) {
    repeat(10) {
        withFrameNanos {}
        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return
    }
}
