package com.ks.streamflix.server

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.PairFinish
import com.ks.streamflix.api.PairStart
import com.ks.streamflix.api.PairStarted
import com.ks.streamflix.api.PairingApi
import com.ks.streamflix.pairing.Pairing
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * SF-055 (found on the Pixel and the TV): two devices pairing with the seeded DEV server's fixed PIN at the same moment. The first
 * success closed the window and dropped the second device's run: "No pairing is open". The fixed DEV window reopens after each use,
 * so a device in the middle of its pairing must still finish. (A production window still closes for good after one success.)
 */
class DevSeedConcurrentPairingTest {
    private val json = ApiV1.json
    private val pin = "4821"

    private class Run(val device: Pairing.Participant, val started: PairStarted)

    private fun start(t: TestServer, client: java.net.http.HttpClient): Run {
        val device = Pairing.Participant(Pairing.CLIENT, pin)
        val r = t.networkSend(client, PairingApi.START, method = "POST", json = json.encodeToString(PairStart("Device", device.round1)))
        assertEquals(200, r.statusCode(), r.body())
        val started = json.decodeFromString<PairStarted>(r.body())
        device.receive(started.round1)
        return Run(device, started)
    }

    private fun finish(t: TestServer, client: java.net.http.HttpClient, run: Run): Int {
        val round2 = run.device.round2()
        run.device.receive(run.started.round2)
        val key = run.device.key(t.server.identity.id)
        val f = t.networkSend(client, PairingApi.FINISH, method = "POST", json = json.encodeToString(PairFinish(run.started.pairingId, round2, Pairing.confirm(key, Pairing.CLIENT, run.started.pairingId))))
        return f.statusCode()
    }

    // issue: SF-055
    @Test fun twoDevicesPairingAtTheSameMomentWithTheFixedPinBothFinish() = TestServer(dev = true).use { t ->
        t.setupOwner(); t.server.seedPairing(1, pin)
        val client = t.pinnedClient()
        val first = start(t, client)
        val second = start(t, client)
        assertEquals(200, finish(t, client, first), "the first device pairs")
        assertEquals(200, finish(t, client, second), "the second, started before the first finished, pairs too")
    }
}
