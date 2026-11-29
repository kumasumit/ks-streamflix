---
type: Specification
title: Administration from the home network
description: "Phase 2, build flag B: a few administration tasks from a browser on the home network, off until a passphrase is set and it is turned on at the server computer."
tags: [security, administration, phase-2, flag-b]
---

# Administration from the home network

Last item of [train 2B](plan-phase2.md), the review's "optional administration from the home network: off by default, its own strong credential over TLS, rate-limited, never remote". Plugin `shared/plugins/network-admin`, behind `Trains.B`. With the flag off nothing changes: the home-network port serves only the API, and no file is read or written. Administration on the server computer is unchanged either way.

## Turning it on

Only on the server computer, on the dashboard's page "Administration from the home network", by the signed-in administrator:

1. Set the administrator passphrase: 15 to 200 characters, at least 5 different ones, not any user's password. User passwords and profile PINs never open anything here.
2. Turn on. The page shows the addresses (`https://<address>:8742/home-admin`, 8752 for DEV) and the certificate's SHA-256 fingerprint to compare with the browser's warning (the certificate is self-signed).

Turning it off, or setting a new passphrase, ends every network session at once. A new passphrase needs no old one **there**, which is the recovery path; from the network it cannot be changed at all.

## What the network may do

| Allowed, signed in | Never from the network |
|---|---|
| Scan a library | First-run setup, user sign-in |
| Remove (revoke) a paired device | Turning it on or off; setting or changing the passphrase |
| Rename the server | Adding or removing libraries; **browsing or naming the computer's folders** (a stolen passphrase could otherwise share any folder) |
| Sign out, choose the page's language | Pairing a device (it would turn a stolen passphrase into a lasting credential), by PIN or QR code |
| | Users, profiles, PINs, device permissions, photo and online-details settings, every other dashboard page |

The pages list library names, device names and their user, and the server's name; no folder path. Widening the list is a new decision.

## Protections

- **Listener:** exactly the paths under `/home-admin` named by the plugin, only while on, only on the home-network TLS listener, and only to loopback, link-local and private addresses (RFC 1918, IPv6 `fc00::/7`). Otherwise the answer is the same "not found" as with the flag off. The paths do not exist on the loopback listener.
- **Train 2D:** the core names the home-network listener (`opensToHome` in `HttpModule.kt`), never "not the loopback one". The remote listener must never pass it.
- **DNS rebinding:** the Host (HTTP/2 `:authority`) must be a home IP address, `localhost`, or the computer's own name (also with `.local`), with the listener's port.
- **Cross-site:** every form needs an `Origin` equal to the page's own and a CSRF token (per session; before sign-in, a `__Host-` cookie repeated in the form). Forms over 4 KB, or of unstated length, are not read. No scripts; framing refused.
- **Session:** `__Host-sf_admin` (`_dev` for DEV), Secure, HttpOnly, SameSite=Strict; 15 minutes idle, 8 hours at most; at most 8; kept hashed, in memory. It opens nothing else: not the API, not the computer's pages. A paired device's credential opens nothing here, and device API access is unchanged.
- **Guessing:** attempts are checked one at a time. 5 wrong from one address lock it for 15 minutes, doubling each further time (at most 16 hours); 20 wrong from all addresses within an hour refuse every sign-in until the hour passes. A locked-out attempt is refused even if right. Turning on or setting the passphrase on the computer starts the counting afresh.
- **Storage:** `plugins/network-admin/settings.json`, owner-only: on or off and the passphrase's PBKDF2-HMAC-SHA256 hash (600,000 iterations). Unreadable means off. Nothing is logged.

## Limits

- Lockouts live in memory: a server restart clears them.
- Any device on the home network can use up the hourly limit and so keep the administrator out from the network; the server computer is never limited.
- A connection a router or tunnel forwards with a private source address looks like home. Never forward the server's port to the internet.
- Refused: VPN addresses in `100.64.0.0/10` (Tailscale) and public IPv6 addresses, even at home. The server listens on IPv4.
- Someone who accepts the browser's warning without comparing the fingerprint can be given a false page that takes the passphrase.
- Not checked in a real browser or from a second device yet.
