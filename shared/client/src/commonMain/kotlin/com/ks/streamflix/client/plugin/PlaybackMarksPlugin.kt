package com.ks.streamflix.client.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.playback.nextEpisode
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_settings_auto_next
import com.ks.streamflix.client.resources.client_settings_auto_skip
import com.ks.streamflix.client.resources.client_settings_off
import com.ks.streamflix.client.resources.client_settings_on
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.ChoiceButton
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** "Skip intros automatically": off unless chosen. */
fun SettingsStore.autoSkipIntro(): Boolean = getString(SettingKeys.AUTO_SKIP_INTRO) == "true"

/** "Play next episode automatically": on unless switched off. */
fun SettingsStore.autoPlayNext(): Boolean = getString(SettingKeys.AUTO_PLAY_NEXT) != "false"

/**
 * Plugin `playback-marks` (pairs with the server plugin): Skip intro, Skip recap and Next episode in
 * the built-in player (specs/plan-skip-intro-next.md, phase 2 train A). Next episode works without
 * the server plugin; the Skip buttons need its marks. The two settings are kept on this device
 * (profiles come with train B).
 */
class PlaybackMarksPlugin(private val enabled: Boolean = Trains.A) : ClientPlugin {
    override val id = "playback-marks"

    override fun install(context: ClientPluginContext) {
        val host = context.host
        if (!enabled || !host.hasPlayer) return
        val settings = host.settings
        context.addPlayDecorator { client, item, request ->
            if (item.kind != ItemKind.EPISODE) return@addPlayDecorator request
            // Neither is worth stopping playback for: without an answer there is no button or card.
            val marks = runCatching { client.playbackMarks(item.id).marks }.getOrDefault(emptyList())
            val next = runCatching { nextEpisode(client.items(item.libraryId), item) }.getOrNull()
            request.copy(guide = PlayGuide(marks, next, settings.autoSkipIntro(), settings.autoPlayNext()))
        }
        context.addSettingsSection {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(Res.string.client_settings_auto_skip, settings.autoSkipIntro()) { settings.putString(SettingKeys.AUTO_SKIP_INTRO, it.toString()) }
                Switch(Res.string.client_settings_auto_next, settings.autoPlayNext()) { settings.putString(SettingKeys.AUTO_PLAY_NEXT, it.toString()) }
            }
        }
    }
}

/** A setting that is on or off, as two buttons (the remote's focus stays on the one pressed). */
@Composable
private fun Switch(label: StringResource, value: Boolean, save: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(value) }
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(true to Res.string.client_settings_on, false to Res.string.client_settings_off).forEach { (choice, text) ->
            ChoiceButton(stringResource(text), on == choice) { on = choice; save(choice) }
        }
    }
}
