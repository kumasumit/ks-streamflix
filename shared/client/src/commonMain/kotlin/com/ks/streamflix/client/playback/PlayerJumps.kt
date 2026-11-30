package com.ks.streamflix.client.playback

import androidx.compose.runtime.staticCompositionLocalOf
import com.ks.streamflix.api.Item

/** What a player that stays for the next video asks the app for. */
class PlayerJumps(
    /**
     * Plays [com.ks.streamflix.client.PlayRequest.previous] or `next` in place of the video left at
     * `positionMs`; `watched` counts that one as watched to its end.
     */
    val episode: (to: Item, positionMs: Long, durationMs: Long, watched: Boolean) -> Unit,
)

val LocalPlayerJumps = staticCompositionLocalOf<PlayerJumps?> { null }
