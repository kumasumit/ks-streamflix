package com.ks.streamflix.client

import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.client.settings.SettingsStore

/**
 * One identity, one server (phase 2, train C; specs/backup-restore.md). A server moved to another
 * computer says which copy it is, a later move with a higher number (never moved: none). The app
 * remembers the highest it has met and refuses an older copy from then on, and refuses both while
 * two are running. Only what a server says over the connection pinned to its key counts: nothing
 * found by discovery is believed until it has proved that key.
 */
internal class ServerCopies(private val settings: SettingsStore, private val host: PlatformHost, private val pairing: DevicePairing) {
    /** Takes in the copy [instance] that answered for [serverId]; false when a later one has been met. */
    fun accept(serverId: String, instance: Long?): Boolean {
        val said = instance ?: 0
        val newest = newest(serverId)
        if (said < newest) return false
        if (said > newest) settings.putString(key(serverId), said.toString())
        return true
    }

    /** A new pairing, made at the server's own screen, or a server removed: what was met before no longer counts. */
    fun forget(serverId: String) = settings.putString(key(serverId), null)

    /**
     * Whether, beside the copy [instance] at [current], another one answers for [serverId]: found on
     * the network, or at one of the [saved] addresses.
     */
    suspend fun another(serverId: String, instance: Long?, current: String, saved: List<String>): Boolean {
        val found = runCatching { host.discover() }.getOrDefault(emptyList()).filter { it.serverId == serverId }.map { it.address }
        var another = false
        for (address in (found + saved).distinct() - current) {
            val info = try {
                StreamflixClient(pairing.transport(serverId), address).info()
            } catch (_: ApiException) {
                continue
            }
            if (info.serverId != serverId || (info.instance ?: 0) == (instance ?: 0)) continue
            // The later of the two is remembered, so the earlier is refused when it answers alone.
            accept(serverId, info.instance)
            another = true
        }
        return another
    }

    private fun newest(serverId: String) = settings.getString(key(serverId))?.toLongOrNull() ?: 0

    private fun key(serverId: String) = "instance.$serverId"
}
