---
type: Specification
title: Reconnecting to a paired server
description: A paired phone, TV or desktop client keeps working when its server's address changes, by finding the same server again on the home network and connecting over the pinned key.
tags: [clients, discovery, pairing, security]
---

# Reconnecting to a paired server

Owner, 2026-12-01: once paired, a device never loses the connection unless the server revokes it. Applies to every app that pairs (phone, Google TV, desktop client), in every build. Code: `AppViewModel.search`; tests: `ChangedAddressTest`.

## Behaviour

- When the saved address does not answer (at the start, on returning to the app, at a failed request, or while playing), the app looks for the server: the addresses it has kept, then every server answering the home network's [discovery](media-server-plan.md) with the **paired server's ID** (never a name or an address alone). With flag D, the signed [home and away](endpoints.md) addresses are tried too.
- The address that answers is saved without asking, and the app carries on. Nobody pairs again or chooses “Change server”.
- While searching, the app shows “Looking for *server name*…”. It tries at most **five times** (each: the kept addresses, then discovery), 2, 4, 8 and 16 seconds apart. “Change server” stays available while starting.
- Not found after five tries: it stops and shows “Unable to connect to *server name*. Pair again with PIN.” with a **Pair again with PIN** button (owner, 2026-12-01). The button opens the PIN screen at the address where the server's ID answers now, else the saved one; the earlier pairing is kept until the new one succeeds. Opening the app again, or returning to it, looks again (five tries).
- Playback that loses the server goes on from the same place at the address found; after five tries without it the player closes, with the same message.
- A revoked device (the server's 401) goes straight to the pairing screen.

## Security

Every try is a TLS connection that accepts only the paired server's key, **checked in the handshake before anything, the credential included, is sent**; from the first search on, the app's requests are pinned to that key alone. An answer to discovery is only a suggestion.

## Limits

- Discovery works on the home network only; a changed address behind a VPN or another network is not found (flag D's addresses cover outside access).
- Without the home-network permission (Android) the server cannot be looked for; the app says so.
