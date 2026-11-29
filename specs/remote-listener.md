---
type: Specification
title: Remote access, the server side
description: "Phase 2, build flag D: a separate, off-by-default TLS listener that answers only the API for paired devices allowed to connect remotely, the switch that stops it, and the hardening against guessing and logged secrets."
tags: [remote-access, security, phase-2, flag-d]
---

# Remote access, the server side

First part of [train 2D](plan-phase2.md) (the second: [Home and away](endpoints.md)), behind `Trains.D`. **D needs B** ([Device permissions](device-permissions.md) say who may connect): with D on and B off, or B on and D off, no port opens, no page or menu item appears and no file is read or written. With D off nothing changes. With D on and B off, the lockouts and the redacted output below still apply.

## The listener

A server of its own (core `RemoteListener`, opened only by plugin `shared/plugins/remote-access`), so closing it leaves the loopback and home listeners running. Its own port (default: home port + 2, so 8744, DEV 8754), TLS with the server's key, HTTP/1.1 only, bound to the same address as the home listener (`--bind`); where that is every IPv4 address (the default), it listens on IPv6 too, and on IPv4 alone if IPv6 cannot be opened. StreamFlix never opens a router port; UPnP is not built.

## What answers

Deny by default. A request passes only when **all** of these hold, checked on every request:

1. Its method and path, exactly as sent, match a listed route.
2. It carries a good device credential, or (stream link and conversion files only) a key that names a device. A credential that is not good refuses the request, whatever else it carries.
3. Every device it names is allowed to connect remotely (`Core.mayConnectRemotely`).

| Listed | Routes |
|---|---|
| Core | `GET` info, libraries, items, details, images, stream; `POST` item link |
| Remote access | `GET` the [signed addresses](endpoints.md) |
| Profiles | list, choose (with PIN), leave |
| Watch state | progress, continue watching, save, watched |
| Playing | subtitles, media details, skip marks, conversions (start, files, stop) |
| Photos | timeline, months, folders, albums (reading only), item, original where the owner allowed it |

Everything else answers "not found": setup, password sign-in and sign-out, password change, pairing (PIN and QR), every browser page, administration (libraries, users, devices, permissions, online details, albums), network administration, `/folders`, status routes. Pairing routes are not even registered there. Discovery is UDP and names only the home port. A plugin opens a route with `openToRemote`, only under its own API path; anything new is closed until listed.

**`/api/v1/info` needs a credential here**, and its `port` is the home port. The apps allow for both: they send the credential over the pinned connection and never take an address from that port.

Refusals: 404 not listed, 401 no good credential, 403 `remote.error.notAllowed`, 413 body too large or chunked, 429 locked out or too many.

## On, off and stop

- Dashboard page `/plugins/remote-access`, administrator on the server computer only: port (1024 to 65535), trusted proxies, on, stop. Off until turned on; left on, it opens again at the next start. If the port cannot open then, the page says so.
- **Stop remote access:** that page, the dashboard's first page, and the macOS menu bar / Windows tray. The port and every connection on it close at once, conversions made from outside stop, and the choice is saved. Home playback goes on. The same switch stops [browser remote access](browser-remote.md).
- Taking remote access from a device closes its remote connections at the next check (every 5 s; limit 15 s); revoking it closes them at once. Home connections stay.
- The page never says it is reachable by itself: it says "Verified" only after [an allowed device came in from the internet](endpoints.md).

## Limits on the port

An IPv6 caller is counted by the first 64 bits of its address.

| What | Limit |
|---|---|
| Connections | 128; 48 not yet accepted; 32 from one address |
| A connection with no accepted request | closed after 15 s, TLS handshake included |
| Nothing read or written | closed after 5 min (a response write stalled 30 s ends sooner) |
| Requests | 1,200 a minute from one address; 4 at once on a connection |
| Request line, headers, body | 4 KB, 8 KB, 64 KB; no chunked body |
| Refused requests (404 without a credential, 401, 413) | 20 from one address lock it for 1 min, doubling up to 1 h; new connections from it are closed |

A device that is merely not allowed, or asks for a home-only route with its good credential, is not counted.

**Trusted proxies:** empty by default, and then `X-Forwarded-For` is ignored. From a listed address (at most 16, numbers only) the last address in it that is not a proxy is the caller **for counting only**; it never allows anything. The home and loopback listeners never read it.

## Guessing and logs (flag D)

- Sign-in: 5 wrong passwords from one address lock it for 1 min, doubling up to 1 h; 20 an hour from all lock everyone until the hour passes. Attempts are checked one at a time. "Open dashboard" and the app's window need no password. The same, counted apart, for a current password given to change it.
- PIN and QR pairing: besides the earlier limits (3 per window, 10 an hour), 5 wrong from one address lock it for 5 min, doubling up to 16 h. A new window does not reset this.
- Everything written to the server's output and error streams has stream keys, credentials, bearer and cookie tokens, the dashboard token, profile sessions, conversion IDs and pairing links replaced by `[removed]`. FFmpeg's own log file holds file paths only.
- All counts are in memory: a restart clears them.

## Data

`plugins/remote-access/settings.json`, owner-only: on or off, port, proxies, the public and router addresses as typed, and the date last verified. Unreadable means off. Never in a backup; a restore sets it aside, so remote access is off after one.

## Dependency watch

`.github/workflows/dependency-watch.yml` runs monthly (from `main` only) and by hand: the shipped Maven libraries are asked of OSV and the bundled FFmpeg version of NVD, names and versions only. It fails on any finding or unexpected answer. Not covered: the Java runtime, libVLC, the playback engine's native FFmpeg. Not yet run.

## Open limits

- Anyone on the internet can fill the 48 waiting places for 15 s at a time, or lock out an address they share (carrier NAT).
- A request admitted in the instant before a change may still be answered.
- IPv6 beside IPv4 is tested on loopback only (`::1`), not bound to every address.
- A browser outside the home uses another listener: [Browser remote access](browser-remote.md). Its connection and request limits are these.
- Not checked: from another network, through a router or a real proxy, the menu bar and tray items by hand.
