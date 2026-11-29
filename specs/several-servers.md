---
type: Specification
title: Several servers per client
description: "Phase 2, build flag B: the phone, TV and desktop client apps keep several paired servers, each with its own pinned key, credential, addresses, profile choice and focus, and switch between them without pairing again."
tags: [security, pairing, clients, phase-2, flag-b]
---

# Several servers per client

Fourth item of [train 2B](plan-phase2.md), behind `Trains.B`, in the apps that pair (phone, TV, macOS and Windows client). The server app's window keeps its one server. With the flag off nothing changes.

## Rules

- Each saved server has an app-made number (never reused), its server ID (the pinned key), credential, up to six addresses (the last one that answered first), name, last profile and, while the app runs, remembered focus. The number is all that leaves the app.
- Requests to a saved server go over a connection that accepts only its key (`pinnedTransport`); the player gets only its key. The apps' shared connection (and Android's process default) trusts only the server in use, plus the one being paired. Pairing a server sends no earlier credential.
- Switching never pairs. A server found or typed again that proves a saved server's key is opened, and its address remembered. When the first address does not answer, the others are tried under the same key. With flag D the server is also found [at home or away](endpoints.md).
- Settings has **Servers**; "Change server" on the pairing, profile and sign-in screens opens the same list: switch, add, remove. Back from adding returns to the server in use. On a TV the focus starts on the server in use and returns to the row or button left; the removal question starts on Cancel.
- Revoked or signed out: only that server loses its credential; its entry stays for pairing again. Removing one asks first, forgets its credential, addresses and Watch Next entries, ends its profile session, and leaves the others. It does not revoke the device on that server: the administrator does.
- Switching ends the profile session left, so a profile server asks "Who's watching?" again (with its PIN, if any), the focus on its last profile.
- Google TV's Watch Next entries carry the server's number: opening one switches to that server first; another viewer, revocation or removal clears that server's entries only.

## Storage and migration

Settings keys `servers`, `server.<n>.*` and one credential per server, `token.<n>`, protected as before: sealed with the Android Keystore key; on desktop a private file `credential-<n>`. With this flag the desktop ones are also kept in the Keychain or DPAPI ([secure storage](secure-storage.md)), underneath the settings, so `ServerCredentials` is unchanged.

The old keys (`server`, `serverId`, `token`, `user`, `profile`) always hold the server in use. At every start the list takes in what they hold, so the first start makes the single server the first entry, and what a build without the flag did there (paired, signed out, chose a profile) is taken over. A switch cut short is finished from the list, so a credential is never read beside another server's key. Existing Watch Next entries are given to the server in use.

## Limits

- A build without the flag shows only the server in use; the others stay stored. Pairing another there adds it to the list at the next flag-on start.
- A build without the flag ignores the new Watch Next entries (they only open the app) and may add a second entry for the same film.
- The old keys keep a second copy of the credential in use.
- Remembered focus is not kept across restarts, as before.
- Not checked on any device, emulator or window.
