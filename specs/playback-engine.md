---
type: Specification
title: Playback engine on the phone and Google TV
description: The built-in player of the Android and Google TV apps runs on ks-utility's playback engine (from KS JaiPlayer) behind StreamFlix's own PlaybackEngine interface; what stays in StreamFlix and what the apps inherit.
tags: [playback, android, google-tv, jaiplayer, dependencies, licences]
---

# Playback engine on the phone and Google TV

Owner's decision (2026-11-29): the built-in player on the phone and Google TV runs on KS JaiPlayer's playback module, in place of direct Media3 use. The module moved to ks-utility (`com.ks:playback-engine`) and StreamFlix takes it from there (owner, 2026-11-29: "switch first"). There is no hand-off to the JaiPlayer app ([the hand-off plan](plan-jaiplayer-default.md) is on hold). JaiPlayer stays a separate app; desktop StreamFlix is unchanged (it has no built-in player).

## How it fits

- **The screen is ks-utility’s `playback-ui`** (`com.ks:playback-ui`, the player screen shared with KS JaiPlayer; owner, 2026-11-30): controls, remote, touch and focus, speed (0.25×, 0.5×, 1–4× in quarter steps), audio and subtitle lists, the Sound panel, clock and end time, Skip intro and recap, Next and Previous episode, “Are you still watching?”. How it behaves is ks-utility’s [shared player screen](https://github.com/kumasumit/ks-utility/blob/dev/specs/playback-ui.md).
- **`PlayerScreen`** (`shared/client/src/androidMain`) feeds it and adds StreamFlix’s own: fit or fill in its app slot, the message while the server converts or is found again, the media session and Picture-in-Picture. One player and one engine stay while episodes follow one another.
- **Sound:** the shared Sound panel; `KeptSound` keeps its choices on the device (an earlier build’s one choice carries over). The screen tells the engine; StreamFlix has no sound options of its own.
- **`ServerEpisodes`** gives it the server’s data: the episodes of the series that follow on without a gap, marks (flag A), subtitle files as outside tracks, and the viewer’s choices. Checked with ks-utility’s test kit (`ServerEpisodesTest`).
- **`PlaybackEngine`** is StreamFlix’s own interface over the engine (state, the server’s subtitle files); `shared` is the same engine as the screen drives it.
- **`JaiPlayerEngine`** implements it on the module's `ExoPlayerEngine` and `VideoSurface`. The module draws the subtitles over the picture (following Android's caption settings) and brings its decoder fallback, its audio fallback and its FFmpeg AC-3 / E-AC-3 decoder.
- **An open panel pauses** (owner, 2026-11-30; `playback-ui`, on by default): audio, subtitles and speed pause playback, which goes on at closing if it was playing; the Sound panel keeps playing (owner: “Sound keeps playing”), as does the episode list.
- **Leaving the app pauses** (owner, 2026-11-30: “Pause at once”): when the app is left (Home, the app switcher, the screen off) playback pauses and the place is saved; it plays on at the return if it was playing. A Picture-in-Picture window keeps playing; closing it leaves the video paused. The app pauses when the activity pauses, stops being the top one, or its window loses the focus (`InUse`; the app switcher does only one of the latter two, by phone; the notification shade pauses too and playback resumes when it closes, owner: “Keep pause, auto-resume”; two apps side by side keep playing); only a phone build with Picture-in-Picture (flag A) waits for the stop, so there the app switcher keeps playing until another app is opened. There is no background audio for video (`AwayPause`).
- **Back** is answered by the shared screen (ks-utility `db817e2`); StreamFlix handles it only while the screen is not shown (the wait for a conversion).
- **A subtitle file reopens the video** in the engine, which forgets the audio chosen; `JaiPlayerEngine` chooses it again.
- **Stays in StreamFlix:** resume (chosen on the item’s page, so the screen asks nothing), watch progress (every 10 s, on pause, on leaving and in the background), the choice of subtitles and the server’s direct / remux / transcode decision. Moving to another episode saves the one left (as watched when its credits were reached) and starts the other at its beginning.
- **No request headers given to the module** (it sends them only to pinned servers, which StreamFlix does not pass yet), so: direct play uses a stream link (`POST /api/v1/items/{id}/link`, the key in the URL, 10 minutes and renewed while used; `PlatformHost.playerSendsHeaders = false`); a transcode or remux is the HLS playlist's address with such a key for that conversion, which the server's playlist repeats on every segment address; subtitle files are fetched by StreamFlix with the sign-in header and handed to the module as files in the app's cache.
- **HLS:** the module carries `media3-exoplayer-hls` (since JaiPlayer `be62c80`); Media3 picks HLS up from the playlist's `.m3u8` name. StreamFlix declares no Media3 library of its own.

**Phase 2, behind build flag A** ([Phase 2](plan-phase2.md); off in a normal build, where the player works as described above):

- **Pinned transport:** `MediaRef.serverPins` is the paired server’s key (its server ID), so the module sends every request, ranges, playlists and segments included, only to a server holding it, with the sign-in header; no stream link. Subtitle files are fetched through the module’s `PinnedHttp`. Without a stored key nothing is played.
- **Capabilities:** the device profile sent to the server comes from the engine’s `capabilities()` (the screen still limits the height).
- **Errors:** an untrusted, refusing or unreachable server has its own message. A decoder, format or open failure asks the server once more with `convert: true`, which always transcodes (nothing copied), from the same position.

## How it is added

Part of the `ks-utility` submodule, included with `includeBuild("ks-utility/kotlin/playback-engine")` (the screen with `includeBuild("ks-utility/kotlin/playback-ui")`); catalogue `ks-playback-engine = { module = "com.ks:playback-engine" }`. Its code is `playback-v1.0.0` with the packages renamed to `com.ks.utility.playbackengine`. Contracts and details: ks-utility's [playback module](https://github.com/kumasumit/ks-utility/blob/dev/specs/playback-module.md) and [playback contract](https://github.com/kumasumit/ks-utility/blob/dev/specs/playback-contract.md). Building the Android apps needs NDK `27.3.13750724` (`androidNdk`, the apps set `ndkVersion`) and CMake 3.22.1, and downloads FFmpeg's pinned source once. The included build finds the Android SDK only through `ANDROID_HOME` (CI sets it; locally `export ANDROID_HOME=…`). Never edit the submodule copy: change ks-utility, then move the pin. Media3 comes only from the engine.

## What the apps inherit

- **Licences:** FFmpeg's `ac3` and `eac3` decoders (LGPL-2.1-or-later) in `libffmpegJNI.so`, a separate shared library. Its licence and notice (`assets/licences/ffmpeg/COPYING.LGPLv2.1`, `NOTICE.txt`) come with the module into every APK and AAB; the source and build script are in the public ks-utility repository, so the library can be rebuilt and replaced. Dolby patent notes as in ks-utility's [playback licences](https://github.com/kumasumit/ks-utility/blob/dev/specs/playback-licences.md). The module's code is MIT; Media3, Compose and kotlinx are Apache-2.0.
- **Size:** release APK 3.16 MB (phone) and 3.16 MB (Google TV), against 1.96 MB in v1.3.1 (local R8 builds, 2026-11-29): about +1.2 MB, of which the FFmpeg library is 0.65 MB (arm64) and 0.52 MB (32-bit ARM).
- **Dependency tree:** no new third-party library; the module needs Media3, Compose and kotlinx, which the apps had. New first-party projects: `com.ks:playback-engine` with its FFmpeg decoder.
