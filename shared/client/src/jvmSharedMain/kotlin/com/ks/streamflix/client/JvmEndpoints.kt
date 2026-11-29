package com.ks.streamflix.client

import com.ks.streamflix.api.ApiV1
import com.ks.streamflix.api.EndpointList
import com.ks.streamflix.api.EndpointsApi
import com.ks.streamflix.api.SignedEndpoints
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal actual fun currentMillis(): Long = System.currentTimeMillis()

internal actual fun verifiedEndpoints(serverId: String, signed: SignedEndpoints): EndpointList? = runCatching {
    val der = Base64.getDecoder().decode(signed.publicKey)
    // The key must be the pinned one before anything it signed counts.
    val id = MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }
    if (id != serverId) return null
    val holds = Signature.getInstance("SHA256withECDSA").run {
        initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)))
        update((EndpointsApi.SIGNED_PREFIX + signed.payload).encodeToByteArray())
        verify(Base64.getDecoder().decode(signed.signature))
    }
    if (!holds) return null
    ApiV1.json.decodeFromString<EndpointList>(signed.payload).takeIf { it.serverId == serverId }
}.getOrNull()
