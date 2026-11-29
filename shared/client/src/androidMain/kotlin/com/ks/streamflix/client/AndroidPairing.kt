package com.ks.streamflix.client

import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.client.net.ApiException
import com.ks.streamflix.client.net.StreamflixClient
import com.ks.streamflix.pairing.Pairing
import com.ks.streamflix.pairing.PairingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

/**
 * PIN pairing on the phone and TV (specs/plan-phase1-security.md): J-PAKE with the server over TLS,
 * the key bound to the certificate this device saw, then the server pinned for good.
 */
class AndroidPairing(override val deviceName: String) : DevicePairing {
    override fun trust(serverId: String) = PinnedTls.pin(serverId)

    override suspend fun begin(server: String) = withContext(Dispatchers.IO) {
        val uri = URI(server)
        PinnedTls.beginPairing(uri.host, uri.port)
    }

    override suspend fun pair(client: StreamflixClient, pin: String, name: String): PairedServer = try {
        val device = withContext(Dispatchers.Default) { Pairing.Participant(Pairing.CLIENT, pin) }
        val started = client.pairStart(PairStart(name, device.round1))
        // The key of the server that answered; a machine in the middle shows its own, and the key below then differs.
        val seen = PinnedTls.seenDuringPairing() ?: throw ApiException(0, "pair.error.wrongPin")
        val (round2, key) = withContext(Dispatchers.Default) {
            device.receive(started.round1)
            val round2 = device.round2()
            device.receive(started.round2)
            round2 to device.key(seen)
        }
        val done = client.pairFinish(PairFinish(started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, started.pairingId)))
        if (done.serverId != seen || !Pairing.confirmMatches(key, Pairing.SERVER, started.pairingId, done.confirm)) throw ApiException(0, "pair.error.wrongPin")
        val credential = String(Pairing.open(key, done.credential))
        PinnedTls.pin(seen)
        PairedServer(seen, done.serverName, credential)
    } catch (e: PairingException) {
        throw ApiException(0, "pair.error.wrongPin")
    } finally {
        PinnedTls.endPairing()
    }
}
