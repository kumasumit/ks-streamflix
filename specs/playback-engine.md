---
type: Specification
title: Playback engine on the phone and Google TV
description: The built-in player of the Android and Google TV apps runs on KS JaiPlayer's playback module behind StreamFlix's own PlaybackEngine interface; what stays in StreamFlix and what the apps inherit.
tags: [playback, android, google-tv, jaiplayer, dependencies, licences]
---

# Playback engine on the phone and Google TV

Owner's decision (2026-11-29): the built-in player on the phone and Google TV runs on KS JaiPlayer's shared playback module (`com.ks.jaiplayer:playback`), in place of direct Media3 use. There is no hand-off to the JaiPlayer app ([the hand-off plan](plan-jaiplayer-default.md) is on hold). JaiPlayer stays a separate app; desktop StreamFlix is unchanged (it has no built-in player).

## How it fits

- **`PlaybackEngine`** (`shared/client/src/androidMain/.../PlaybackEngine.kt`): StreamFlix's own interface: open a URL at a start position; play, pause, seek, speed; audio and subtitle tracks and external subtitle files; a state stream (position, duration, buffering, ended, errors, tracks); a video surface. `PlayerScreen` (StreamFlix's screen and controls) drives it: full screen; on the phone touch controls, on the TV OK, Left/Right, Down (next audio track) and Up or Menu for audio, subtitles, speed (0.5–3×), sound preset (the module's audio effects, remembered on the device) and fit/fill; the picture moves up while controls cover a subtitle.
- **`JaiPlayerEngine`** implements it on the module's `ExoPlayerEngine` and `VideoSurface`. The module draws the subtitles over the picture (following Android's caption settings) and brings JaiPlayer's decoder fallback, its audio fallback and its FFmpeg AC-3 / E-AC-3 decoder.
- **Stays in StreamFlix:** resume, watch progress (every 10 s and on exit), the choice of subtitles, the server's direct / remux / transcode decision, the controls and D-pad keys. Down on the remote (or a tap on the audio line) picks the next audio track.
- **No request headers given to the module** (it sends them only to pinned servers, which StreamFlix does not pass yet), so: direct play uses a stream link (`POST /api/v1/items/{id}/link`, the key in the URL, 6 hours; `PlatformHost.playerSendsHeaders = false`); a transcode or remux is the HLS session's own URL (the session id is its key); subtitle files are fetched by StreamFlix with the sign-in header and handed to the module as files in the app's cache. The server is unchanged.
- **HLS:** the module carries `media3-exoplayer-hls` (since JaiPlayer `be62c80`); Media3 picks HLS up from the playlist's `.m3u8` name. StreamFlix declares no Media3 library of its own.
- **Not built:** StreamFlix has no "next episode" yet; a TV series plays one episode at a time.

**Not used yet (phase 2):** the contract's pinned transport (`MediaRef.serverPins` and `headers`), its finer error codes (every error shows the same message) and its capability report.

## How it is added

A git submodule at `ks-jaiplayer/`, pinned to the module's tag `playback-v1.0.0` (commit `1f2fb25`, KS JaiPlayer 1.13.0; owner's decision 2026-11-29; a production release needs a `playback-v*` tag), under its [playback contract](https://github.com/kumasumit/ks-jaiplayer/blob/playback-v1.0.0/specs/playback-contract.md), included with `includeBuild("ks-jaiplayer")`, which offers only `:shared:playback` and `:shared:ffmpeg`. Catalogue: `jaiplayer-playback = { module = "com.ks.jaiplayer:playback" }`; `androidNdk` matches JaiPlayer's catalogue and the apps set `ndkVersion`. Building the Android apps needs that NDK and CMake 3.22.1, and downloads FFmpeg's pinned source once. The included build finds the Android SDK only through `ANDROID_HOME` (CI sets it; locally `export ANDROID_HOME=…`). Never edit the submodule copy: change ks-jaiplayer, then move the pin. Kotlin, Compose Multiplatform and AGP versions must match JaiPlayer's catalogue; Media3 comes only from the module.

## What the apps inherit

- **Licences:** FFmpeg's `ac3` and `eac3` decoders (LGPL-2.1-or-later) in `libffmpegJNI.so`, a separate shared library. Its licence and notice (`assets/licences/ffmpeg/COPYING.LGPLv2.1`, `NOTICE.txt`) come with the module into every APK and AAB; the source and build script are in the public ks-jaiplayer repository, so the library can be rebuilt and replaced. Dolby patent notes as in JaiPlayer's [licences](https://github.com/kumasumit/ks-jaiplayer/blob/dev/specs/licences.md). The module's code is MIT; Media3, Compose and kotlinx are Apache-2.0.
- **Size:** release APK 3.16 MB (phone) and 3.16 MB (Google TV), against 1.96 MB in v1.3.1 (local R8 builds, 2026-11-29): about +1.2 MB, of which the FFmpeg library is 0.65 MB (arm64) and 0.52 MB (32-bit ARM).
- **Dependency tree:** no new third-party library; the module needs Media3, Compose and kotlinx, which the apps had. New first-party projects: `com.ks.jaiplayer:playback` and its FFmpeg decoder.
