package com.ks.streamflix.plugins.remoteaccess

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.EndpointList
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.SignedEndpoints
import com.ks.streamflix.server.domain.ServerIdentity
import kotlinx.serialization.encodeToString
import java.security.Signature
import java.util.Base64

/** Signs the endpoint lists with the server's identity key, the one the apps pin (specs/endpoints.md). */
internal class EndpointSigner(private val identity: ServerIdentity, private val clock: () -> Long) {
    private var last = 0L

    /** The time, so it still rises after a restart or a move, and never twice the same. */
    @Synchronized
    private fun sequence(now: Long): Long = maxOf(now, last + 1).also { last = it }

    fun sign(home: List<String>, remote: List<String>): SignedEndpoints {
        val now = clock()
        val list = EndpointList(
            identity.id, sequence(now), now, now + EndpointsApi.LIFETIME_MILLIS,
            home.take(EndpointsApi.MAX_HOME), remote.take(EndpointsApi.MAX_REMOTE),
        )
        val payload = ApiV1.json.encodeToString(list)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(identity.privateKey)
            update((EndpointsApi.SIGNED_PREFIX + payload).encodeToByteArray())
            sign()
        }
        val base64 = Base64.getEncoder()
        return SignedEndpoints(payload, base64.encodeToString(identity.certificate.publicKey.encoded), base64.encodeToString(signature))
    }
}
