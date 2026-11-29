package com.ks.streamflix.plugins.qrpairing

import java.net.Inet4Address
import java.net.NetworkInterface

/** This computer's IPv4 addresses on home networks (the server listens on IPv4), real adapters first. */
internal fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        // Wi-Fi and Ethernet before the adapters of virtual machines and containers.
        .sortedBy { i -> if (listOf("vmnet", "vbox", "docker", "veth", "bridge", "br-", "virtual", "vethernet", "hyper-v").any { it in "${i.name} ${i.displayName}".lowercase() }) 1 else 0 }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is Inet4Address && it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
        .distinct()
}.getOrDefault(emptyList())
