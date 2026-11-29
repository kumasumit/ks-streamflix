---
type: Specification
title: Home and away
description: "Phase 2, build flag D: the server's signed list of addresses, how the apps find it at home or away over the pinned connection, and the dashboard's remote access steps, checks and test from outside."
tags: [remote-access, security, clients, phase-2, flag-d]
---

# Home and away

Second part of [train 2D](plan-phase2.md), behind `Trains.D`, with B as for the [remote listener](remote-listener.md): without B or D nothing changes. Code: plugin `shared/plugins/remote-access`; apps `HomeAway.kt` and `AppViewModel`.

## Signed addresses

`GET /api/v1/plugins/remote-access/endpoints`, on the home listener and the remote one, answers only a paired device that sends its credential in the `Authorization` header. A browser (cookie, owner session, no credential) gets 401, so **home addresses are on no page and in no list a browser gets** ([browser remote access](browser-remote.md) does not open this route).

Answer: `payload` (JSON), the server's public key (DER) and an ECDSA P-256 / SHA-256 signature, made with the identity key, over `KS-STREAMFLIX-ENDPOINTS/1`, a newline and the payload.

| Field | Meaning |
|---|---|
| `serverId` | the pinned key's hash |
| `sequence` | the time in milliseconds, always higher than the one before |
| `issuedAt`, `expiresAt` | 30 days apart |
| `home` | the computer's home IPv4 addresses with the home port (at most 8) |
| `remote` | only while remote access is on, to a device allowed to connect remotely: the typed public address (with its port, else the remote port), then up to 2 internet IPv6 addresses of Wi-Fi and Ethernet where the remote port is open for IPv6 (at most 4) |

An app keeps a list only when, in this order: the key hashes to the pinned ID, the signature holds, the server ID matches, it has not expired and is good for at most 30 days, every address is `host:port`, and its sequence is not below the kept one's (an expired one counts no more). It is checked again each time it is read. It is asked for over the pinned connection after pairing, at the start, on returning to the app and after finding the server again. Pairing again or removing the server forgets it.

## Finding the server (phone, TV, desktop client)

For a saved, paired server:

1. Home first: the addresses the app has met (the last that answered first), then the list's. Each gets **500 ms to connect** (2 s for the answer).
2. Then the list's remote addresses (5 s to connect, 10 s to answer).
3. Every try is a connection that accepts only the pinned key, **checked in the TLS handshake, before the credential or anything else is sent**.
4. Nothing answers: again after 2, 4, 8, 16, 32, 60, 60 … seconds; **after 5 minutes it stops**, says so and offers **Try again**. The screen says it is looking; while starting, "Change server" stops the search.
5. The server's own 401 (revoked) or 403 (not allowed from outside) ends it at once, with that reason.

It starts: at the start of the app, on returning to it (so home is preferred again), when a request finds no server (not again for 30 s), on "Try again", and when playback fails for the network. **Playback** then continues from the same place at the address found, with the same pinned key; a retry that fails where it started is not repeated. A remote address is never saved as a home one.

If the system refuses the home network permission (Android), only the remote addresses are tried.

## Dashboard steps

`/plugins/remote-access`, administrator on the server computer only: choose devices; turn on (port, proxies); router guidance (reserved address, firewall, IPv6 firewall rule, one port only, no UPnP, VPN behind CGNAT); the public address or name, and optionally the internet address the router shows; checks; test from outside.

**Public address:** a name or IPv4 / IPv6 address with an optional port; no scheme or path. Saving it does not restart the port.

**Checks** use only what is typed and this computer's adapters: no name is looked up and no outside service is asked. They report a private or shared (100.64.0.0/10) public address; a router address that is shared (CGNAT), private (another router or provider network in front) or different from the typed address; a shared address on this computer (VPN or provider); and internet IPv6, present or not. **No check says the port can be reached.**

**Verified:** the page says "Verified on <date>" only after the remote listener accepted a request of a device allowed to connect remotely whose address (behind a trusted proxy, the one it names) is an internet one, not the typed public or router address and not in this computer's IPv6 networks. Only the date is kept (renewed at most hourly). Another port or public address clears it; while off the page shows "Not verified yet".

## Limits and decisions to confirm

- A router that loops its public address back is recognised only when the address was typed as numbers; with only a name, such a request from home could count as verified. The server cannot tell mobile data from any other internet connection.
- The date is of the last proof; a changed internet address or router setting is not noticed.
- An app learns a new remote address, or that remote access went off, only when it next reaches the server. With a changing address and no name, away devices lose it until they come home.
- An app that stays open while moving between networks changes address at the next failed request or return to the app, not by itself; coming home while remote still works keeps the remote address until then.
- Only the remote listener answers on IPv6; the home listener is as before. Whether IPv6 is the computer's temporary address cannot be told apart.
- The 500 ms applies to every home address, a typed [VPN](vpn-guide.md) address included.
- External players (a stream link) are not part of this.
- Decided here: lifetime 30 days; home answer time 2 s; the 30 s rest; two IPv6 addresses; the date renewed hourly.
- **Not checked:** another network, mobile data, a real router, CGNAT or IPv6 route, any device, emulator or window, the page in a browser, Windows, the IPv4 + IPv6 port bound to all addresses (tests use loopback).
- [Browser remote access](browser-remote.md) never gives a browser these addresses.
