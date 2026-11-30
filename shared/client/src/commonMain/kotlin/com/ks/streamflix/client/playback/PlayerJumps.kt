package com.ks.streamflix.client.playback

import androidx.compose.runtime.staticCompositionLocalOf
import com.ks.streamflix.api.Item

/** What the TV player’s episode buttons ask the app for. */
class PlayerJumps(
    /** Plays [com.ks.streamflix.client.PlayRequest.previous] or `next` in this player’s place, once the player saved its place. */
    val episode: (to: Item, positionMs: Long, durationMs: Long) -> Unit,
)

val LocalPlayerJumps = staticCompositionLocalOf<PlayerJumps?> { null }
