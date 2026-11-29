package com.ks.streamflix.server.domain

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

private val VIRTUAL = listOf("vmnet", "vbox", "docker", "veth", "bridge", "br-", "virtual", "vethernet", "hyper-v")

private fun NetworkInterface.isVirtualAdapter() = VIRTUAL.any { it in "$name $displayName".lowercase() }

/** This computer's IPv4 addresses on home networks (the server listens on IPv4), real adapters first. */
fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        // Wi-Fi and Ethernet before the adapters of virtual machines and containers.
        .sortedBy { if (it.isVirtualAdapter()) 1 else 0 }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is Inet4Address && it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
        .distinct()
}.getOrDefault(emptyList())

/** Every address of this computer's network adapters, VPNs included, for the remote access checks. */
fun interfaceAddresses(): List<InetAddress> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
}.getOrDefault(emptyList())

/** This computer's IPv6 addresses that are meant for the internet, from its Wi-Fi and Ethernet adapters. */
fun globalIpv6Addresses(): List<InetAddress> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.isVirtualAdapter() }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is Inet6Address && internetAddress(it) }
        // Without the adapter's name, which means nothing elsewhere.
        .map { InetAddress.getByAddress(it.address) }
        .distinct()
}.getOrDefault(emptyList())

/**
 * Whether [address] is one on the internet: not this computer, a home or private network, a
 * provider's shared (carrier-grade NAT) range or another special range. For IPv6 only 2000::/3,
 * without the documentation, Teredo and 6to4 ranges.
 */
fun internetAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val b = address.address.map { it.toInt() and 0xff }
    if (address is Inet4Address) {
        return !(b[0] == 0 || b[0] >= 240 || sharedAddress(address) || b[0] == 192 && b[1] == 0 && b[2] == 0 || b[0] == 198 && b[1] in 18..19)
    }
    val teredo = b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0
    val sixToFour = b[0] == 0x20 && b[1] == 0x02
    val documentation = b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8
    return b[0] and 0xe0 == 0x20 && !teredo && !sixToFour && !documentation
}

/** 100.64.0.0/10: shared by a provider's customers (carrier-grade NAT); some VPNs, Tailscale among them, use it too. */
fun sharedAddress(address: InetAddress): Boolean =
    address is Inet4Address && address.address[0].toInt() == 100 && address.address[1].toInt() and 0xc0 == 64
