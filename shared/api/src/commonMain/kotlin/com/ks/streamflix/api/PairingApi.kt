package com.ks.streamflix.api

import kotlinx.serialization.Serializable

/**
 * Device pairing (specs/plan-phase1-security.md). The owner starts a pairing on the server
 * computer and reads its 4-digit PIN to the device; the device and the server run J-PAKE with it
 * over TLS (two requests), bind the result to the certificate the device sees, and the device
 * receives its own credential. Numbers are lowercase hex.
 */
object PairingApi {
    const val START = "${ApiV1.BASE}/pair/start"
    const val FINISH = "${ApiV1.BASE}/pair/finish"
    /** The owner, on the server computer: open, read or close the pairing window. */
    const val WINDOW = "${ApiV1.BASE}/pair/window"
    /** The owner, on the server computer: paired devices; `DELETE …/{id}` revokes one. */
    const val DEVICES = "${ApiV1.BASE}/devices"
    /** The device credential's scheme in `Authorization: Bearer sfd1.<deviceId>.<secret>`. */
    const val CREDENTIAL_PREFIX = "sfd1."
}

/** J-PAKE round 1: g^x1, g^x2 and their Schnorr proofs. */
@Serializable
data class JpakeRound1(val participant: String, val gx1: String, val gx2: String, val proofX1: List<String>, val proofX2: List<String>)

/** J-PAKE round 2: A and its Schnorr proof. */
@Serializable
data class JpakeRound2(val participant: String, val a: String, val proofX2s: List<String>)

@Serializable
data class PairStart(val deviceName: String, val round1: JpakeRound1)

@Serializable
data class PairStarted(val pairingId: String, val round1: JpakeRound1, val round2: JpakeRound2)

/** [confirm] is the device's MAC over its view of the pairing (key and certificate). */
@Serializable
data class PairFinish(val pairingId: String, val round2: JpakeRound2, val confirm: String)

/** [credential]: the device credential, AES-GCM under the pairing key (nonce || ciphertext, hex). */
@Serializable
data class PairDone(val serverId: String, val serverName: String, val deviceId: Long, val confirm: String, val credential: String)

/** A paired device, for the owner's list. */
@Serializable
data class Device(val id: Long, val name: String, val userId: Long, val userName: String, val createdAt: Long, val lastSeen: Long)

@Serializable
data class DeviceList(val devices: List<Device>)

/** Opens a pairing window for [userId]. */
@Serializable
data class OpenPairing(val userId: Long)

/** The open pairing window, for the owner's screen: the PIN to read to the device, until [expires]. */
@Serializable
data class PairWindow(val pin: String, val userId: Long, val expires: Long, val failures: Int)
