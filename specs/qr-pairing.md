---
type: Specification
title: Pairing by QR code
description: "Phase 2, behind its own QR flag, off in every build: phones and desktop clients pair with a QR code or its link, accepting only the server key it names and proving its one-time secret on that TLS connection; phase 2 pairs by PIN."
tags: [pairing, security, phase-2, flag-b]
---

# Pairing by QR code

Second item of [train 2B](plan-phase2.md), built, and then put behind a switch of its own (owner, 2026-11-30: "No QR for now"; [Phase 2](plan-phase2.md), B6). **Phase 2 pairs by PIN on every device** ([Phase 1](plan-phase1-security.md)).

It needs `Trains.B` **and** `Flags.QR` (`streamflix.flags=QR` in `gradle.properties` or `-Pstreamflix.flags=QR`, generated beside the trains; empty, so off in every build, also with B). Off, the plugin installs nothing, the apps show nothing and the phone app takes no pairing link (`mobile/android/src/qr`). `QrPairingPlugin(enabled = …)` and `AppViewModel(qr = …)` take it as a default, so tests inject it; the flags-on CI also builds with the flag. No library is added.

## The code

Plugin `qr-pairing` (server). The administrator opens `/devices/qr` on the server computer (linked from the dashboard's settings), chooses a user and gets a QR code, and the same link as text for a desktop client:

`ksstreamflix-pair:v1?s=<server ID>&k=<secret>&e=<expires>&a=<IPv4:port>` (up to four `a`)

- `s`: SHA-256 of the server's public key. `k`: 128 random bits (`SecureRandom`). `e`: seconds since 1970 by the server's clock, five minutes ahead.
- A DEV build writes and takes only `ksstreamflix-dev-pair:` ([DEV variant](dev-variant.md)).
- The server keeps the secret in memory only. One window at a time: a new one ends the old secret; a restart ends it.
- Apps accept private, link-local and loopback IPv4 addresses only, so a link never sends them elsewhere.

## Protocol

1. The app shows the address and server ID and waits for its owner's confirmation. Nothing is contacted before.
2. It opens a TLS connection of its own (`shared/pairing`, `QrClient`), trying each address. The handshake accepts only a certificate whose key hashes to `s`; otherwise it fails there and no request is sent.
3. `POST /api/v1/plugins/qr-pairing/challenge`: a 256-bit nonce, good once for 60 s **on this connection only**, with the server's name, API version and DEV mark. The app refuses another API version, and a DEV app a production server, before proving anything.
4. `POST …/prove` on the same connection: the device name and `HMAC-SHA256(k, device ‖ server ID ‖ nonce ‖ name)`.
5. The server checks it, spends the secret, makes the device credential and answers with `HMAC-SHA256(k, server ‖ server ID ‖ nonce ‖ name ‖ device ID ‖ credential)`, which the app checks. The app then pins `s`.

Each HMAC message starts with the label `ks-streamflix qr pairing v1`; every field is preceded by its length, so field boundaries cannot move. HMAC is the platform's `javax.crypto.Mac`.

## Binding to the TLS session

Java 17 and Android expose no TLS exporter, so the binding is made of two things:

- **The device's side:** it sends the proof only inside the connection whose server key it has checked against the code. A machine in the middle cannot complete that handshake without the server's private key.
- **The server's side:** the nonce is an attribute of the TLS connection it was issued on (the Netty channel) and is read once. A proof arriving on any other connection finds no nonce, or another one, and fails. A captured proof is worthless on a later connection.

The proof does not cover keying material of the TLS session itself. Someone holding the server's private key could impersonate the server; that breaks every pairing and pinned request, not only this one.

## Limits on attempts

Three wrong proofs close the window; ten failed proofs within an hour stop QR pairing until the hour has passed (its own count, apart from the PIN's). A proof without a nonce of its connection is refused and not counted, since nothing is checked. A window pairs one device. A user removed meanwhile is not paired, nor a later one with the same ID.

## Apps

- Phone: the camera app opens the link (`src/trainB/AndroidManifest.xml`, phone app only); it can also be pasted on the Connect and Pair screens.
- macOS and Windows client: pasted on the same screens. No URL scheme is registered.
- TV: no link, no field.
- Pairing while another server is in use keeps it until the new one has paired.

## The QR code

`QrCode.kt` in the plugin: byte mode, level M, versions 1 to 15; no library. Tests: the standard's codeword vectors, format and version tables, capacities, and whole codes equal to Apple CoreImage's. On 2026-11-30, 92 codes equalled CoreImage's module for module (same mask; the mask choice sometimes differs, both valid) and 92 of the encoder's own decoded in Apple's Vision.

## What a photographed code allows

Until it is used, replaced or expires (five minutes), anyone who has the code **and** reaches the server on the home network can pair one device as the chosen user. The owner then sees a device they don't know, or their own code refused, and revokes it on the dashboard.

## Open limits

- Not checked on devices: whether phone camera apps offer to open a `ksstreamflix-pair:` link (some only open web links). Scanning inside the app needs libraries the owner has not approved ([Progress](progress.md)).
- Another app on the phone can register the same scheme; Android then asks which to open, and the one chosen gets the secret. In-app scanning would avoid this.
- Android's own system log may record the opened link (readable with `adb`); the secret is spent on pairing.
- The device credential's storage is as before ([Desktop client](desktop-client.md#security)); Keychain and DPAPI are a later item.
