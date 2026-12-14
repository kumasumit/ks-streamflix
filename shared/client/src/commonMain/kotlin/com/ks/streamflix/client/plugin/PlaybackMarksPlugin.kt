package com.ks.streamflix.client.plugin

import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Trains
import com.ks.streamflix.client.playback.PlayGuide
import com.ks.streamflix.client.playback.nextEpisode
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_settings_auto_next
import com.ks.streamflix.client.resources.client_settings_auto_skip
import com.ks.streamflix.client.settings.SettingKeys
import com.ks.streamflix.client.settings.SettingsStore
import com.ks.streamflix.client.ui.OnOffSetting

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
        // Settings, Playback: two drop-downs, On or Off (specs/settings-page.md).
        context.addPlaybackSetting {
            OnOffSetting(Res.string.client_settings_auto_skip, settings.autoSkipIntro(), "settingAutoSkip") { settings.putString(SettingKeys.AUTO_SKIP_INTRO, it.toString()) }
        }
        context.addPlaybackSetting {
            OnOffSetting(Res.string.client_settings_auto_next, settings.autoPlayNext(), "settingAutoNext") { settings.putString(SettingKeys.AUTO_PLAY_NEXT, it.toString()) }
        }
    }
}
