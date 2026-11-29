---
type: Playbook
title: Reaching the server through a VPN
description: How to use StreamFlix away from home through Tailscale, WireGuard or a router's VPN, with no port forwarding and nothing added to StreamFlix.
tags: [remote-access, vpn, guide]
---

# Reaching the server through a VPN

A VPN puts your device on your home network from anywhere. It is the way in when your provider uses CGNAT, and opens nothing in StreamFlix to the internet. StreamFlix contains no VPN software; install and manage it yourself, under its provider's terms.

**Leave StreamFlix's remote access off**: it is for connections without a VPN. Do not forward the home network port.

First, **pair the device at home** as usual. The app checks the server's key on every connection, through a VPN too.

## Router VPN

Many routers have a VPN server (WireGuard or OpenVPN).

1. Turn it on in the router, and add each device as the router describes. It needs a public IPv4 or IPv6 address, so it may not work behind CGNAT.
2. On the device, install the VPN app and import the configuration.
3. Away from home, connect the VPN. The device reaches the server at its usual home address: StreamFlix needs no change.

## WireGuard on your own computer or box

1. Run a WireGuard server at home (for example on the router or an always-on computer) and route your home network's addresses through it.
2. Add each device as a peer, with those addresses in its allowed addresses.
3. As with a router VPN, the usual home address then works. If your setup routes only the VPN's own addresses, add the server by its VPN address, as for Tailscale.

## Tailscale

1. Install Tailscale on the server computer and on each device, signed in to the same network. A subnet router that shares your home network makes the usual home address work, and nothing below is needed.
2. Otherwise connect Tailscale on the device, open StreamFlix, choose **Change server**, **Add a server**, and type the server computer's Tailscale address (and port, if not 8742).
3. The app recognises the server by its key, without pairing again, and remembers that address beside the home one.

## If it does not connect

- Check that the VPN is connected on both ends.
- Let the server computer's firewall accept the home network port from the VPN.
- Two networks using the same addresses (your friend's and yours) can hide the server; change your home network's range, or use the VPN's own address.
- The app gives each home address half a second to accept the connection. On a very slow link choose **Try again**.
- "Verified" on the dashboard is about remote access without a VPN; a VPN connection does not set it.

**Not checked:** none of these setups has been tried with StreamFlix. The app's phone-width screens for "Change server" are those of [several servers](several-servers.md), which needs flag B.
