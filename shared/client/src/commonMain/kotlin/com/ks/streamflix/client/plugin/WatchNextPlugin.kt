package com.ks.streamflix.client.plugin

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.api.Trains
import com.ks.streamflix.api.WatchStateApi
import com.ks.streamflix.client.net.StreamflixClient

/**
 * One entry of the system's "Watch Next" row. It leaves the app, so it holds what the row shows and
 * the item's id only: never a server address, key or token.
 */
data class WatchNextEntry(
    /** One entry per series, and one per film: a later episode takes the earlier one's place. */
    val key: String,
    val itemId: Long,
    /** The film's title, or the series' name. */
    val title: String,
    val episodeTitle: String?,
    val season: Int?,
    val episode: Int?,
    val positionMs: Long,
    /** 0 while unknown. */
    val durationMs: Long,
    /** The next episode, not yet watched; otherwise something to continue. */
    val upNext: Boolean,
    /** The app's own name for the saved server the item is on (several servers); never its address or ID. */
    val server: String? = null,
)

/** The system's row (Google TV). Calls return at once and are carried out in order. */
interface WatchNextRow {
    fun put(entry: WatchNextEntry)
    fun remove(key: String)
    fun clear()
    /** Removes the entries of one saved server (several servers). */
    fun clearServer(server: String)
    /** Gives the entries that name no server to [server]. */
    fun adopt(server: String)
}

/** [server] keeps apart the entries of saved servers, which use the same IDs. */
fun watchNextKey(item: Item, server: String? = null): String {
    val key = item.series?.takeIf { item.kind == ItemKind.EPISODE }?.let { "series:${item.libraryId}:$it" } ?: "item:${item.id}"
    return if (server == null) key else watchNextServerPrefix(server) + key
}

/** How the key of every entry of the saved server [server] starts. */
fun watchNextServerPrefix(server: String) = "server:$server:"

private fun watchNextEntry(item: Item, positionMs: Long, durationMs: Long, upNext: Boolean, server: String?): WatchNextEntry {
    val series = item.series?.takeIf { item.kind == ItemKind.EPISODE }
    return WatchNextEntry(
        watchNextKey(item, server), item.id, series ?: item.title, item.title.takeIf { series != null },
        item.season.takeIf { series != null }, item.episode.takeIf { series != null }, positionMs, durationMs, upNext, server,
    )
}

/**
 * Plugin `watch-next` (the Google TV app, phase 2 train A): what is being watched appears in the
 * system's Watch Next row, leaves it when watched to the end, and gives way to the next episode.
 */
class WatchNextPlugin(private val row: WatchNextRow, private val enabled: Boolean = Trains.A) : ClientPlugin {
    override val id = "watch-next"

    override fun install(context: ClientPluginContext) {
        if (!enabled || !context.host.hasPlayer) return
        context.addPlaybackListener(object : PlaybackListener {
            override suspend fun started(client: StreamflixClient, item: Item) = row.put(watchNextEntry(item, 0, 0, upNext = true, client.serverKey))
            override suspend fun progress(client: StreamflixClient, item: Item, positionMs: Long, durationMs: Long) = save(item, positionMs, durationMs, client.serverKey)
            override suspend fun stopped(client: StreamflixClient, item: Item, positionMs: Long, durationMs: Long) = save(item, positionMs, durationMs, client.serverKey)
        })
        context.addSignOutListener { server -> if (server == null) row.clear() else row.clearServer(server) }
        context.addServerListener(object : ServerListener {
            override fun adopted(server: String) = row.adopt(server)
        })
    }

    private fun save(item: Item, positionMs: Long, durationMs: Long, server: String?) {
        // Not opened yet, or failed to: the row stays as it was.
        if (durationMs <= 0 || positionMs <= 0) return
        // Finished as the server counts it.
        if (positionMs >= durationMs * WatchStateApi.WATCHED_SHARE) row.remove(watchNextKey(item, server))
        else row.put(watchNextEntry(item, positionMs, durationMs, upNext = false, server))
    }
}
