package com.ks.streamflix.client

import com.ks.streamflix.api.Item
import com.ks.streamflix.api.ItemKind
import com.ks.streamflix.client.net.StreamflixClient
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Cards show the name the server's metadata gives (a song's tag title, an episode's name from TMDB),
 * not the file's name. Only songs and episodes are asked; a failed or empty answer keeps the file's name.
 */
internal object TitledItems {
    private val known = LinkedHashMap<String, String>()

    private fun wants(item: Item) = item.kind == ItemKind.SONG || item.kind == ItemKind.EPISODE

    /** [items] with their metadata titles, at most [limit] of them asked about (the others are kept as they are). */
    suspend fun of(client: StreamflixClient, items: List<Item>, limit: Int = 30): List<Item> = coroutineScope {
        val gate = Semaphore(4)
        items.mapIndexed { index, item ->
            if (index >= limit || !wants(item)) return@mapIndexed async { item }
            val key = "${client.cacheKey}|${item.id}"
            async {
                val title = synchronized(known) { known[key] }
                    ?: gate.withPermit { runCatching { client.details(item.id).title }.getOrNull() }
                        ?.takeIf { it.isNotBlank() }
                        ?.also { found -> synchronized(known) { known[key] = found; if (known.size > MAX_KNOWN) known.remove(known.keys.first()) } }
                if (title == null) item else item.copy(title = title)
            }
        }.map { it.await() }
    }

    private const val MAX_KNOWN = 500
}
