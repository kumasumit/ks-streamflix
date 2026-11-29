package com.ks.streamflix.server.http

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** How the remote listener binds and counts (specs/remote-listener.md). */
class RemoteAddressTest {
    private fun counted(address: String) = countedAs(InetAddress.getByName(address))

    @Test fun everyIpv4AddressAlsoMeansIpv6AndAnyOtherIsKept() {
        assertEquals(listOf("::", "0.0.0.0"), bindHosts("0.0.0.0"))
        assertEquals(listOf("127.0.0.1"), bindHosts("127.0.0.1"))
        assertEquals(listOf("192.168.1.2"), bindHosts("192.168.1.2"))
    }

    @Test fun theLimitsCountAnIpv6CallerByItsNetworkAndAnIpv4OneByItsAddress() {
        assertEquals(counted("2400:1::5"), counted("2400:1:0:0:ffff:ffff:ffff:ffff"))
        assertNotEquals(counted("2400:1::5"), counted("2400:1:0:1::5"))
        assertNotEquals(counted("203.0.113.7"), counted("203.0.113.8"))
        // An IPv4 caller on the dual-stack port stays an IPv4 one.
        assertEquals("203.0.113.7", counted("::ffff:203.0.113.7"))
    }
}
