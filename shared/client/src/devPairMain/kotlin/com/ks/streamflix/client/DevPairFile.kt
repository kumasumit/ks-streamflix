package com.ks.streamflix.client

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * SF-034: a DEV client pairs by itself with the seeded DEV test server, so device tests need no typing of a PIN.
 * The input is the test server's `dev-test-server.json` (written next to its data by `--seed`). Only a DEV client
 * ([PlatformHost.isDev]) reads it; a production client ignores it ([com.ks.streamflix.client.ui.AppViewModel.devAutoPair]).
 */
class DevPairFile(
    /** `host:port` of the test server, the first of its addresses (else its own computer). */
    val address: String,
    val pin: String,
    /** The profile to watch as, when the server asks (the file's `viewer`). */
    val viewer: String?,
    /** The server's id: pairing with any other server is refused. */
    val serverId: String?,
    /** Profile name to PIN, for the profiles the seed locks with a PIN. */
    val profilePins: Map<String, String> = emptyMap(),
) {
    companion object {
        fun parse(text: String): DevPairFile? {
            val o = try { Json.parseToJsonElement(text).jsonObject } catch (_: Exception) { return null }
            fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val address = ((o["addresses"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: str("localAddress") ?: return null
            val pin = str("pin")?.takeIf { it.matches(Regex("[0-9]{4}")) } ?: return null
            val pins = (o["profilePins"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[0-9]{4,8}")) }?.let { k to it } }?.toMap().orEmpty()
            return DevPairFile(address, pin, str("viewer"), str("serverId"), pins)
        }
    }
}
