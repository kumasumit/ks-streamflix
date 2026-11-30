---
type: Policy
title: Constraints
description: The platform constraints every change to KS StreamFlix must keep.
tags: [constraints, policy]
status: draft
---

# Constraints

## Android and Google TV apps

- **D-pad first.** Every screen must be usable with the remote's arrow, select, and back keys. Restore focus to the last item when returning to a screen. Back from the player returns to the exact row and item.
- **Lean means lean.** Keep the release APK small (its size is [reported](quality-budgets.md), not limited). Ask before adding a dependency. Prefer what's already in Media3, Compose, and Room.
- **Low-RAM TVs.** Load images at their display size. Never keep a full-resolution bitmap in a row. Cap the decoded-image cache.
- **10-foot UI.** Overscan-safe margins are 48dp horizontal, 27dp vertical.
- **Separate phone and Google TV apps** (KS-Suite [platform folders](https://github.com/kumasumit/ks-suite/blob/main/specs/platform-folders.md)): `mobile/android` and `tv/google-tv`, same package name, version and keystore, the TV versionCode plus 1,000,000,000. The TV app requires `android.software.leanback`, does not require `android.hardware.touchscreen`, has a banner (320×180) for the TV home row and the `com.ks.streamflix.FORM_FACTOR` meta-data; the layout follows the app, not the device.
- Watch progress and favourites live on the server, per user. Any local database in the apps needs a `Migration` plus an exported schema for every schema change.

## Media folders and macOS privacy

macOS guards Desktop, Documents, Downloads, removable and network volumes per app. The first access asks the owner; a refusal looks like a folder that cannot be opened. The server checks that a folder opens when it is added, keeps the items of anything it cannot open (unavailable, never removed), and names it on the dashboard. The app's `Info.plist` says why it asks (`desktop/mac/build.gradle.kts`). The Mac apps are not signed with a Developer ID, so a new install may ask again. Folder browsing on the dashboard lists folder names for the signed-in owner on this computer only.

## Network, ports and discovery

Read from the code on `dev` (2026-11-29, phase 1, not released). Production v1.3.1 still serves plain HTTP on 8742.

**Implemented**

| Use | Port (DEV) | Listens on | Notes |
|---|---|---|---|
| Apps: API, direct play, HLS | TCP 8742 (8752) | all addresses | TLS only, paired devices |
| Setup, administration, browser pages, the desktop window | TCP 8743 (8753) | 127.0.0.1 | plain HTTP, this computer only |
| Discovery | UDP 8742 (8752) | all addresses | custom protocol (below) |
| Remote access | none | none | not built |

- **Discovery** is a custom UDP broadcast, not mDNS/Bonjour/DNS-SD: no multicast, no UDP 5353. A client sends `KS-STREAMFLIX-WHO-IS-THERE/1` to 255.255.255.255, each interface's broadcast address and itself; the server answers the sender (unicast) with JSON: name, TLS port, version, API version, server ID. The server sends nothing unasked. IPv4 broadcast only. A typed address is the fallback. `--port` moves the TCP ports, not the UDP port.
- **Local only:** broadcasts are not routed, so discovery needs no internet and no router port forwarding. The server does not itself refuse other source addresses: a port the owner forwarded would reach the TLS listener.
- **Firewall:** inbound TCP and UDP 8742 (DEV 8752); nothing for 8743. No installer adds a rule (with phase 2's flag C the Windows server offers one itself: [Windows firewall rule](windows-firewall.md)), and the apps declare no network keys. The owner's Mac has the application firewall off; the macOS prompt (and macOS 15+ local network privacy) and the Windows Defender prompt are **not verified**.
- **Android 17:** the apps target API 37, so they declare `ACCESS_LOCAL_NETWORK` ([local network protection](https://developer.android.com/privacy-and-security/local-network-permission)) and ask for it (shown as “Nearby devices”) before discovery, connecting or pairing; refused, the app says how to allow it. Builds before 2026-11-29 on `dev`, and v1.3.1, lack it: the likely reason the Pixel 11 could not reach the server over Wi-Fi. Verified on the Pixel 11 (DEV 1.5.0 at `87adf53`): the question appears, refusing explains it, and after allowing, the app finds the server over Wi-Fi, pairs, plays and is revoked.

**Discovery verified**

| Part | How |
|---|---|
| Server answer | test (`DiscoveryPluginTest`, loopback; Linux CI and the Mac, not run on Windows) |
| Android phone | emulator (API 36); Pixel 11 (API 37) over Wi-Fi at `87adf53` |
| Google TV | emulator; the Lumio TV found a server over Wi-Fi with an earlier DEV build, not yet with phase 1 |
| macOS, Windows clients | code only (the window normally uses its own server) |

**Proposed, not built** ([architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j)): three separate listeners (administration; local; remote on its own port, off by default, forwarded by the owner, never by the server); optional LAN administration with its own credential; DNS-SD `_ks-streamflix._tcp` only if broadcast stays unreliable; a Windows firewall rule for private networks in the `.msi`.

## Server

- The database schema has a version number and a migration step for every change; a library is never lost on upgrade.
- Passwords are stored only as PBKDF2 hashes; session tokens and device credentials come from `SecureRandom`, and the server keeps only hashes of them. The home network gets TLS only, to paired devices; setup and administration only on the server computer ([phase 1](plan-phase1-security.md)). No telemetry: the server contacts nothing the owner has not switched on.
- Files are served by item id only, and only files inside a library folder; a path from a request is never opened.
- Every route that serves an item checks the access rules (libraries per user, age limits); a hidden item answers "not found", as if it did not exist.
- **A photo's own file is never sent** (it carries where it was taken): apps and browsers get the resized picture ([Songs and Photos](plan-songs-photos.md)).
- **The server's name** is the computer's until the owner types another on the dashboard (on this computer only); it is kept in `server-name` in the data folder.
- **Windows releases as a beta** (owner, 2026-11-29; KS-Suite release cycle, "Windows releases as beta"): accepted on the automated checks (the `.msi` installs, the server starts, the app is uninstalled, tests pass), labelled Beta in the release notes until the owner's test on a real Windows machine passes. Known limits on Windows: without an NVIDIA or AMD graphics card, video conversion goes through Media Foundation and may run in software (slower); Intel Quick Sync is not used.
- **FFmpeg is bundled in the desktop apps** (v1.4.0, [Per-platform optimization plan](plan-per-platform.md) step 4): FFmpeg 9.1 built from its official source (SHA-256 and the release key checked), LGPL 2.1 only, as shared libraries beside `ffmpeg` and `ffprobe` in the app's resources, with `LICENSE.txt` and `SOURCE.txt` (source address and configure flags). Every demuxer and decoder; only the encoders, muxers, filters and protocols the server uses (`gradle/bundled-ffmpeg.gradle.kts`). H.264: VideoToolbox on macOS; NVENC, AMF, then Media Foundation on Windows. `STREAMFLIX_FFMPEG_DIR` points at another build. Without FFmpeg the server still runs and direct play still works; a missing FFmpeg is a clear message, never a crash.
- An "Open in JaiPlayer" option sends an explicit `ACTION_VIEW` intent to `com.ks.jaiplayer`. It falls back to the built-in ExoPlayer when JaiPlayer isn't installed.

These rules are also in `CLAUDE.md`, where they are loaded into every AI-assisted session; change both together.
- **Releases follow the suite cycle** (KS-Suite [release cycle](https://github.com/kumasumit/ks-suite/blob/dev/specs/release-cycle.md)): work on `dev`, automated tests, a DEV build, the owner's manual test, then a production release only with the owner's explicit approval for that app and platform. A feature raises MINOR, a fix raises PATCH. Never commit or release while a test fails.
- **The desktop server runs until Quit** (macOS and Windows): closing the window leaves it in the menu bar or the notification area (Compose `Tray`); `--background` starts it there without the window, which is how a start at login runs it. Start at login is on by default in production (set once; Settings ▸ On this computer turns it off), off by default in a DEV build, and only in the installed app (`jpackage.app-path`). While a stream is answered, or one ended less than 3 minutes ago (`StreamActivity`), the computer does not sleep. Each OS uses its own means, in its platform folder, with no added library: a LaunchAgent and `caffeinate -i` on macOS (`MacSystem`), the `HKCU\…\Run` value and `SetThreadExecutionState` through PowerShell on Windows (`WindowsSystem`).
