package com.ks.streamflix.client

import com.ks.streamflix.client.settings.SettingsStore
import com.ks.utility.playbackui.SoundMode
import com.ks.utility.playbackui.SoundSettings
import com.ks.utility.playbackui.SoundStore

private const val SOUND_SETTING = "playerSound"

/** The choice an earlier build kept: one mode's name, under its own names. */
private val EARLIER = mapOf(
    "Original" to SoundMode.Original, "Dialogue" to SoundMode.ClearDialogue, "Loud" to SoundMode.LoudClear,
    "Night" to SoundMode.Night, "Cinema" to SoundMode.Cinema, "Bass" to SoundMode.BassBoost,
)

/** The viewer's choices in the shared player's Sound panel, remembered on this device. */
class KeptSound(private val settings: SettingsStore) : SoundStore {
    override fun load(): SoundSettings {
        // Untouched sound until the viewer chooses otherwise (the owner’s default).
        val kept = settings.getString(SOUND_SETTING) ?: return SoundSettings(video = SoundMode.Original, music = SoundMode.Original)
        EARLIER[kept]?.let { return SoundSettings(video = it, music = SoundMode.Original) }
        val values = kept.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        fun mode(name: String) = SoundMode.entries.firstOrNull { it.name == values[name] } ?: SoundMode.Original
        return SoundSettings(
            video = mode("video"), music = mode("music"),
            bass = values["bass"]?.toIntOrNull()?.coerceIn(0, 10) ?: 0,
            dialogue = values["dialogue"]?.toIntOrNull()?.coerceIn(0, 10) ?: 0,
            equalizer = values["equalizer"].orEmpty().split(',').mapNotNull { it.toIntOrNull()?.coerceIn(-12, 12) },
        )
    }

    override fun save(settings: SoundSettings) {
        this.settings.putString(
            SOUND_SETTING,
            "video=${settings.video.name};music=${settings.music.name};bass=${settings.bass};dialogue=${settings.dialogue};equalizer=${settings.equalizer.joinToString(",")}",
        )
    }
}
