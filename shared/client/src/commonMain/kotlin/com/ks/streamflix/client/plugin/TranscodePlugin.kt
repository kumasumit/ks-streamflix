package com.ks.streamflix.client.plugin

import com.ks.streamflix.api.PlayMethod
import com.ks.streamflix.api.PlaybackRequest
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.api.Item

/**
 * Plugin `transcode` (pairs with the server plugin): asks the server how to play each item on this
 * device. Direct play keeps the file; a remux or transcode plays the server's HLS stream, which has
 * the item's whole length, so seeking works as for the file. The server's session is stopped when
 * playback stops. Quiet without a device profile (the desktop apps) or without the server plugin.
 */
class TranscodePlugin : ClientPlugin {
    override val id = "transcode"

    /** The server conversion running, and the client that asked for it. */
    @Volatile private var session: Pair<StreamflixClient, String>? = null

    /** Ends it on its own server: through [client] when that is the same one. */
    private suspend fun stop(client: StreamflixClient) {
        session?.let { (asker, id) -> (if (asker.serverKey == client.serverKey) client else asker).stopSession(id) }
        session = null
    }

    override fun install(context: ClientPluginContext) {
        context.addPlayDecorator { client, item, request ->
            // Read at the first play: asking the player what it can do takes a moment.
            val profile = context.host.deviceProfile ?: return@addPlayDecorator request
            stop(client)
            val decision = try {
                client.playback(item.id, PlaybackRequest(profile, request.startMs, request.burnSubtitleIndex, request.convert, request.audio?.streamIndex))
            } catch (e: ApiException) {
                // A server without the plugin answers 404: play the file. Other refusals (busy, no FFmpeg) are shown.
                if (e.status == 404) return@addPlayDecorator request else throw e
            }
            if (decision.method == PlayMethod.DIRECT) return@addPlayDecorator request
            session = decision.sessionId?.let { client to it }
            // A conversion carries the one chosen audio: there is nothing left to pick in the player.
            request.copy(url = client.url(decision.path), hls = true, audio = null)
        }
        context.addPlaybackListener(object : PlaybackListener {
            override suspend fun stopped(client: StreamflixClient, item: Item, positionMs: Long, durationMs: Long) {
                stop(client)
            }
        })
    }
}
