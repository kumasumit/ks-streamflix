---
type: Specification
title: Desktop client for macOS and Windows
description: Phase 2, build flag A - the desktop app becomes KS StreamFlix Server, and a new KS StreamFlix client for macOS and Windows pairs by PIN and plays through ks-utility's playback engine on a pinned connection.
tags: [playback, desktop, macos, windows, security, release, phase-2]
---

# Desktop client for macOS and Windows

Built in [phase 2](plan-phase2.md), train 2A, behind build flag A (`-Pstreamflix.trains=A`). With the flag off the client's projects do not exist and the desktop app is as released.

## The two apps

| | Server (the former desktop app) | Client |
|---|---|---|
| Name (DEV adds " DEV") | KS StreamFlix Server | KS StreamFlix |
| macOS bundle ID (DEV adds `.dev`) | `com.ks.streamflix`, unchanged | `com.ks.streamflix.client`, Apple silicon only |
| MSI UpgradeCode | unchanged ([DEV variant](dev-variant.md)) | `f2e638d9-310f-4d68-9e12-61ee0dbb62e1`; DEV `a1f16e81-0819-4ae3-a57f-f4f4412830c6` |
| Windows install folder | the app's name | `KS StreamFlix Client` (DEV `… Client DEV`), so it never shares the old server's folder |
| Settings (`java.util.prefs`) | `com/ks/streamflix(-dev)/client`, unchanged | `com/ks/streamflix-desktop-client(-dev)` |
| Data | `…/KS StreamFlix`, unchanged | `…/com.ks.streamflix.client(.dev)` (the credential file) |
| Release file | `ks-streamflix-vX.Y.Z-server-macos-arm64.dmg`, `…-server-windows-x64.msi` | `ks-streamflix-vX.Y.Z-macos-arm64.dmg`, `…-windows-x64.msi` |
| Playback libraries | none | libVLC 3.0.24 (LGPL plugins), JNA, `com.ks:playback-engine` |

Only the server's visible name changes (menu bar, tray, window, installer): its identity, data folder, settings, LaunchAgent label and Windows `Run` value stay.

## Code

- `shared/desktop-client` (`:shared:desktop-client`, package `com.ks.streamflix.client.desktop`): host, pinned connection, credential file, player, window. `desktop/mac/client` and `desktop/windows/client`: entry points, installers, icons, keeping the display awake.
- `shared/client/src/playingMain`: the code of every app with its own player (PIN pairing with J-PAKE, the server key, the engine's capabilities and error codes), compiled by Android and by the desktop client; the server app does not carry it.
- Screens (pairing, home, details, Photos, settings) are the shared app's; the plugins are the phone's without the JaiPlayer hand-off and Watch Next.

## Security

- Pairing: PIN and J-PAKE as the phone ([Phase 1](plan-phase1-security.md)).
- **API:** HTTPS only, and only to a server holding a paired key, checked in the TLS handshake (`PinnedServer`); system certificate authorities count for nothing. While pairing, the key read from that address is accepted there only.
- **Playback:** `MediaRef.serverPins` and the sign-in header go to the engine, whose loopback proxy serves libVLC: direct play, HLS (remux, conversion) and subtitles. Without a pin nothing is played.
- Update checks go to GitHub with the system's certificate checks.
- **Credential storage (until train 2B):** the device credential is a plain file only the user can read (`credential` in the data folder; mode 0600 in a 0700 folder, on Windows an owner-only access list). With flag B it is moved to the Keychain or DPAPI ([secure storage](secure-storage.md)).

## Player

| Key | Does |
|---|---|
| Space, K, media play key | play or pause (also a click on the picture) |
| Left, Right | 10 s back or on |
| Up, Down; M | volume; mute |
| A; C | audio tracks; subtitles: the first press shows the list, the next ones pick the next entry |
| [ ] | slower, faster |
| F | full screen (also a double click) |
| S | Skip intro or recap, also after the button faded ([plan](plan-skip-intro-next.md)) |
| N | the next episode, any time there is one |
| Escape | the list, then the Skip button or card, then full screen, then the player |

macOS uses the engine's video layer (`native/JaiVideoLayer.m`) and libVLC options as KS JaiPlayer does.

## Updates

Each app takes only its own release file (`desktopReleaseFile`); DEV builds never update. **Order of the first release:** copies already installed take the larger `.dmg` or `.msi` of a release, whatever its name. Before a release holds both apps, either a server release with this updater (the bridge) comes out, or the server's file stays the larger (macOS, 2026-11-30: server 94.3 MB, client 85.6 MB; Windows not measured).

On a Mac the old server is `KS StreamFlix.app`, which is the client's name: update the server first (it becomes `KS StreamFlix Server.app`), then open it once so its start-at-login item points at the new place. The client ignores a `--background` start.

## Releases

A manual run of the release workflow with `trains=A` is a DEV build with both desktop apps (ks-utility's shared workflow, dev `af1b293`, passes `streamflix.trains=A` as a Gradle property; nothing is switched on in `gradle.properties`). A tag, or a run without it, builds the single desktop app. A release fails if the client's file is larger than the server's (Windows: 0.7 MB smaller on 2026-11-30). `ci.yml` still expects the server's old name and must change when flag A is switched on for a release.

## Sizes (macOS, 2026-11-30, local build)

Client: `.dmg` 85.6 MB, app 169 MB (libVLC part 46 MB). Server: `.dmg` 94.3 MB, app 161 MB.

## Tests

`:shared:desktop-client:test` (flag A): the player's keys and episode steps; the credential file and file names; the screens drawn off screen in both languages; and, against the real server, pairing, a server with another key refused on later requests, and playback through the bundled libVLC without sound or window (direct with a subtitle and seeks, remux, conversion, another key refused). The playback test is skipped without FFmpeg or the bundled libVLC (`:desktop:mac:client:bundleVlc`); `-Pstreamflix.vlc=<folder>` tests a packaged copy.

## Limits and open items

- **Engine (for ks-utility):** `VlcPlayerEngine.stop()` frees the frame buffers on the caller's thread while libVLC may still write them, which crashes where the app draws the frames (Windows, and a Mac without the video layer). The client opens nothing instead (`stopSafely`).
- **Engine (for ks-utility):** a stream's HDR information is not read (colours are guessed from the picture's size), so "Dolby and HDR as JaiPlayer plays a file" is not met for HDR over the network until the engine does.
- Not checked: the client's window on a real screen (video layer, full screen, keys, mouse), HDR and Dolby by ear and eye, a packaged Windows client, an installed copy.
- No sound presets, fit or fill, picture-in-picture or media keys outside the window.
