---
type: Plan
title: Phase 1 - server security and storage
description: The approved scope, design choices and acceptance criteria of StreamFlix phase 1 (server and security, no JaiPlayer change), taken from the owner-approved architecture review.
tags: [plan, security, tls, pairing, storage, transcode, phase-1]
---

# Phase 1: server security and storage

**Approved spec:** the [StreamFlix architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j) (version 5, owner-approved 2026-11-29; private). Authorized by the owner on 2026-11-29 ("yes, start Streamflix in two parts") under the KS-Suite autonomous standard ([working method](https://github.com/kumasumit/ks-suite/blob/dev/specs/working-method.md#autonomous-execution)). This page records only the scope and the choices made while building it; the review holds the reasoning.

## In phase 1 (no JaiPlayer change)

1. **Server identity and TLS:** a persistent key pair and self-signed certificate made on first start; the server ID is the SHA-256 of its public key. The home-network listener speaks TLS only; plain HTTP stays on the loopback address for this computer. The server ID is in `/api/v1/info` and the discovery answer.
2. **First-run setup and administration on this computer only:** setup answers only on loopback. The browser pages (administration included) are served on loopback, opened from the menu bar or tray with a single-use local token exchanged for an `HttpOnly`, `SameSite=Strict` session; Host and Origin checks against DNS rebinding; a CSRF token on every form.
3. **Pairing:** the owner starts a pairing for a user; the device proves a 4-digit PIN through J-PAKE (Bouncy Castle, NIST 3072-bit group: its EC variant's messages cannot be rebuilt from the wire through the public API), bound to the server's certificate fingerprint. QR pairing is not built in phase 1 (it needs a camera screen). Success gives a unique 256-bit device credential (the server keeps only its hash). PIN: 5 minutes, one use, 3 tries, and at most 10 failed pairings an hour. No password sign-in from devices. Apps older than this release cannot reach the TLS port; they update from GitHub as usual, then pair.
4. **Revocation:** revoking a device, or removing its user, refuses its next request and closes its open streams within 15 seconds.
5. **Stream links** carry the device, last 10 minutes and are re-issued; a transcode session belongs to its device. Keys and tokens never appear in logs.
6. **External drives:** a missing drive's items are marked unavailable (never deleted); a moved or renamed file keeps its watch progress (matched by size and a hash of its first and last 1 MB); a folder is also stored by volume, so a changed drive letter or mount point is found again; mounts are noticed.
7. **Transcoding:** encoders are detected at start by a test encode; absent ones (`libx264`, `h264_qsv`) are never tried; the software fallback is an encoder the bundled FFmpeg contains; when video cannot be converted, the app says so plainly.

## Phase 2 (later, not started)

Client playback on JaiPlayer's tagged playback module (pinned transport for every media request), the macOS and Windows client players and the server/client packaging split. The pin moved to that tag, `playback-v1.0.0`, before the phase 1 release (owner's decision 2026-11-29), without using its new features. Until then the Android apps pin the server's key for the whole process (Java's default TLS settings, which Media3's HTTP source uses), with no change in the module.

## Acceptance (phase 1)

- A request to setup or an administration page from another address is refused; the local token works once and expires in 60 s.
- The home-network port answers only TLS with the server's certificate; a client that pinned another key refuses it.
- Pairing with the right PIN gives a credential; a wrong PIN fails, 3 failures end the pairing, a MITM certificate makes pairing fail.
- A revoked device's next request answers 401 and an open stream stops within 15 s (measured in a test).
- No token, key or PIN in log lines (test).
- An unplugged drive's items show as unavailable; a renamed file keeps its progress; a folder found on another drive letter is relinked.
- No encoder is tried that the bundled FFmpeg lacks; a file that cannot be converted answers a clear error.
- `./gradlew check`, `ks-suite-check` and CI pass; one DEV build; a short manual checklist for the owner.

## Not in this phase (from the review, still open)

QR pairing; the server key and the device credential in DPAPI or Keychain (the server key is a password-protected file readable by its user only; the phone and TV use the Android Keystore); administration from the home network with its own credential; browser playback from another device (the pages are on the server computer only); viewing profiles; several servers per app; remote access. Each needs its own go-ahead before it is built.

**Backup and restore: owner-accepted known gap** (2026-11-29, "Leave it out for now"). The review's P1 blocker, backups with the encrypted identity export, stays out of phase 1, and phase 1 may release without it; it comes in a later phase. Until then a lost or damaged data folder loses libraries, users, watch progress and the server's identity, so every device must pair again.
