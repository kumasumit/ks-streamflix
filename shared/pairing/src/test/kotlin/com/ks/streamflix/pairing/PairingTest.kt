package com.ks.streamflix.pairing

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PairingTest {
    private val cert = "a".repeat(64)

    /** Runs J-PAKE between a server with [serverPin] and a device with [clientPin]; returns both keys. */
    private fun run(serverPin: String, clientPin: String, serverCert: String = cert, clientCert: String = cert): Pair<ByteArray, ByteArray> {
        val server = Pairing.Participant(Pairing.SERVER, serverPin)
        val client = Pairing.Participant(Pairing.CLIENT, clientPin)
        val c1 = client.round1
        server.receive(c1)
        val s1 = server.round1
        val s2 = server.round2()
        client.receive(s1)
        val c2 = client.round2()
        client.receive(s2)
        server.receive(c2)
        return server.key(serverCert) to client.key(clientCert)
    }

    @Test
    fun `the same PIN gives both sides the same key and the confirmations match`() {
        val (s, c) = run("4821", "4821")
        assertContentEquals(s, c)
        assertTrue(Pairing.confirmMatches(s, Pairing.CLIENT, "p1", Pairing.confirm(c, Pairing.CLIENT, "p1")))
    }

    @Test
    fun `a wrong PIN gives different keys`() {
        val (s, c) = run("4821", "4822")
        assertFalse(s.contentEquals(c))
        assertFalse(Pairing.confirmMatches(s, Pairing.CLIENT, "p1", Pairing.confirm(c, Pairing.CLIENT, "p1")))
    }

    @Test
    fun `a different certificate on the device side (a machine in the middle) gives different keys`() {
        val (s, c) = run("4821", "4821", clientCert = "b".repeat(64))
        assertFalse(s.contentEquals(c))
    }

    @Test
    fun `a confirmation for another side or pairing does not match`() {
        val (s, _) = run("1234", "1234")
        assertFalse(Pairing.confirmMatches(s, Pairing.CLIENT, "p1", Pairing.confirm(s, Pairing.SERVER, "p1")))
        assertFalse(Pairing.confirmMatches(s, Pairing.CLIENT, "p1", Pairing.confirm(s, Pairing.CLIENT, "p2")))
    }

    @Test
    fun `sealed data opens only with its key and fails when changed`() {
        val (s, c) = run("0000", "0000")
        val box = Pairing.seal(s, "credential".toByteArray())
        assertContentEquals("credential".toByteArray(), Pairing.open(c, box))
        assertFailsWith<PairingException> { Pairing.open(ByteArray(32), box) }
        val tampered = box.dropLast(2) + if (box.endsWith("00")) "01" else "00"
        assertFailsWith<PairingException> { Pairing.open(c, tampered) }
    }

    @Test
    fun `a forged round 1 is refused`() {
        val server = Pairing.Participant(Pairing.SERVER, "1111")
        val forged = Pairing.Participant(Pairing.CLIENT, "1111").round1.let { it.copy(gx1 = "1") }
        assertFailsWith<PairingException> { server.receive(forged) }
        assertFailsWith<PairingException> { Pairing.Participant(Pairing.SERVER, "1111").receive(forged.copy(gx1 = "zz")) }
    }

    @Test
    fun `PINs are four digits and HKDF matches RFC 5869 test case 1`() {
        repeat(200) { assertTrue(Pairing.newPin().matches(Regex("\\d{4}"))) }
        val okm = Pairing.hkdf("0b".repeat(22).unhex(), "000102030405060708090a0b0c".unhex(), "f0f1f2f3f4f5f6f7f8f9".unhex(), 42)
        kotlin.test.assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", okm.hex())
    }
}
