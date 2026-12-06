package com.ks.streamflix.client

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.EndpointList
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.SignedEndpoints
import com.ks.streamflix.client.settings.SavedServer
import com.ks.streamflix.client.settings.SavedServers
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlin.time.TimeSource

// Finding the server: after its address changed (specs/reconnect.md), and at home or away (phase 2, train D; specs/endpoints.md).

/** The time, as the search for the server needs it. */
interface AppClock {
    /** Milliseconds since 1970, for what expires. */
    fun now(): Long

    /** Milliseconds that only ever rise, for how long something has taken. */
    fun elapsed(): Long

    suspend fun pause(millis: Long)
}

object SystemClock : AppClock {
    private val started = TimeSource.Monotonic.markNow()
    override fun now() = currentMillis()
    override fun elapsed() = started.elapsedNow().inWholeMilliseconds
    override suspend fun pause(millis: Long) = delay(millis)
}

internal expect fun currentMillis(): Long

/** The list in [signed] when the key hashing to [serverId] really signed it, for that server; else null. */
internal expect fun verifiedEndpoints(serverId: String, signed: SignedEndpoints): EndpointList?

/** How one round of the search treats an address, and how long the search goes on. */
internal object Search {
    /** At home a server accepts the connection at once. */
    const val HOME_CONNECT_MILLIS = 500
    /** Its answer, TLS included, may take a little longer on a slow TV or computer. */
    const val HOME_READ_MILLIS = 2_000
    const val REMOTE_CONNECT_MILLIS = 5_000
    const val REMOTE_READ_MILLIS = 10_000
    /** A saved address without a signed list: it may be a slow way (a VPN), so it gets longer. */
    const val SAVED_CONNECT_MILLIS = 3_000
    const val FIRST_PAUSE_MILLIS = 2_000L
    /** How often a lost server is looked for before the app gives up: about 15 s in all (owner, 2026-12-06; was 5 tries, over 30 s). */
    const val ATTEMPTS = 3
    /** How often a shown server is checked, and how long that check waits (SF-038). */
    const val WATCH_MILLIS = 4_000L
    const val WATCH_CONNECT_MILLIS = 1_500
    const val WATCH_READ_MILLIS = 2_500
    /** After a search, a failing request does not start the next one by itself for this long. */
    const val REST_MILLIS = 30_000L
}

/** Where a server may be tried: `https://host:port`. */
internal data class Candidate(val address: String, val home: Boolean)

private val ENDPOINT = Regex("""(\[[0-9A-Fa-f:.]{2,45}]|[A-Za-z0-9.-]{1,253}):([0-9]{1,5})""")

private fun endpoint(text: String) = ENDPOINT.matchEntire(text)?.groupValues?.get(2)?.toInt()?.let { it in 1..65_535 } == true

/** The signed addresses kept for each saved server. Nothing is kept or used unless its signature holds. */
internal class ServerEndpoints(private val servers: SavedServers, private val clock: AppClock) {
    /** The list kept for [server], checked again against its pinned key; null when there is none still good. */
    fun kept(server: SavedServer): EndpointList? {
        val text = servers.endpoints(server.key) ?: return null
        val signed = runCatching { ApiV1.json.decodeFromString<SignedEndpoints>(text) }.getOrNull() ?: return null
        return good(server.serverId, signed)
    }

    /**
     * Keeps [signed], which came over a connection pinned to [server]'s key, unless its signature,
     * server, dates or addresses are wrong, or it is older than the one kept.
     */
    fun accept(server: SavedServer, signed: SignedEndpoints): Boolean {
        val list = good(server.serverId, signed) ?: return false
        if (list.sequence < (kept(server)?.sequence ?: Long.MIN_VALUE)) return false
        servers.putEndpoints(server.key, ApiV1.json.encodeToString(signed))
        return true
    }

    private fun good(serverId: String, signed: SignedEndpoints): EndpointList? {
        val list = verifiedEndpoints(serverId, signed) ?: return null
        if (list.expiresAt <= clock.now() || list.expiresAt - list.issuedAt !in 1..EndpointsApi.LIFETIME_MILLIS) return null
        if (list.home.size > EndpointsApi.MAX_HOME || list.remote.size > EndpointsApi.MAX_REMOTE) return null
        return list.takeIf { (it.home + it.remote).all(::endpoint) }
    }

    /** Where to try [server], in order: the home addresses (the one that answered last first), then those from outside. */
    fun candidates(server: SavedServer): List<Candidate> {
        val list = kept(server)
        val home = (server.addresses + list?.home.orEmpty().map { "https://$it" }).distinct()
        val remote = list?.remote.orEmpty().map { "https://$it" }.filter { it !in home }
        return home.map { Candidate(it, home = true) } + remote.map { Candidate(it, home = false) }
    }
}
