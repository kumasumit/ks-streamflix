---
type: Plan
title: Songs and Photos libraries
description: "Approved by the owner on 2026-11-29: Photos and Songs as library kinds alongside Movies and Series; Photos in phase 1, Songs in the DEV build after the 2026-11-30 release."
tags: [plan, photos, songs, music, libraries]
---

# Songs and Photos libraries

**Status:** approved by the owner, 2026-11-29 ("Approve as recommended"). **Photos is part of phase 1** (owner, 2026-11-29: "Add to phase 1"), on the phone, Google TV and the browser on the server computer; the desktop client's Photos screens come with phase 2's desktop clients. **Songs** is in the DEV build after the 2026-11-30 release, not after phase 2 (owner, 2026-11-30: “Fixes only tonight”). Made by Claude Opus 5.5 · medium effort in the KS-Suite orchestrator session. The page view is the "Songs & Photos" tab of the [Streamflix Progress Review](https://claude.ai/artifact/RKGJjsGiZkgV9PywCQCygR).

**Songs, built on `dev` 2026-12-01** ([Progress](progress.md)): the server plugin, browser playback, the apps’ lists and playlists, and playback on the shared player with queue, repeat, Shuffle from the lists and, on the phone, background play with media controls. **The four gaps, built on `dev` 2026-12-02:** (1) a song list shows “Stopped at m:ss” from the user’s watch state (a song stopped within its first 5 s, or heard to its end, shows none); (2) cards on the home rows and “Continue watching” show a song’s tag title and an episode’s TMDB name, not the file’s name (the `songs` plugin gives the song’s title as its details title; the app asks for songs and episodes only, up to 30 per row); (3) on Android the song’s cover is in the media session and the media notification, so the lock screen shows it; (4) a client that does not list ALAC (every browser, the Android profile) is sent AAC: the server converts it to HLS, with no cover picture in the stream. Other song formats still play from their file. **After the emulator round (2026-12-02):** a song opened from a card or search plays at once, under its tags’ title with its artist and album (`GET /plugins/songs/songs/{item}`; an older server answers “not found” and the app shows the item page as before). Cards keep two lines, break long names after a dot, underscore or hyphen and end in an ellipsis. Not built: the TV keeping music on its home screen, desktop media keys.

## Library kinds

| Kind | State | Files | Organised by | Plays or shows with |
|---|---|---|---|---|
| Movies | built | MKV, MP4, AVI and the rest | title and year; optional TMDB | the playback engine |
| Series | built | the same | series, season, episode | the playback engine |
| Photos | planned | JPEG, HEIC/HEIF, PNG, WebP, GIF; phone videos (MOV, MP4) in photo folders | date taken (timeline); folders as albums | the app's image viewer; videos through the playback engine |
| Songs | planned | audio (MP3, AAC/M4A, FLAC, ALAC, Opus, Ogg Vorbis, WAV) and music videos (MP4, MKV and the other video files in a Songs folder) | artists, albums, songs, folders, playlists | the playback engine's audio path |

"Add a library" keeps one form; its Kind list reads Movies, Series, Songs and Photos.

## Decisions

| # | Decision |
|---|---|
| SP1 | Two server plugins, `photos` and `songs`, on the existing plugin model. Scanner, folder watching, unavailable drives, volume identity and move matching are reused unchanged. |
| SP2 | New tables per kind: photo, album; artist, album, track, playlist. A rename or move keeps a photo's albums and a song's play counts, by the same size-and-hash matching films use. |
| SP3 | **No new third-party library.** Java ImageIO reads JPEG and PNG; the bundled FFmpeg reads HEIC, WebP, video frames, audio tags and embedded covers. |
| SP4 | Thumbnails and covers are made on demand at the size shown, cached on disk with a size cap, made at low priority, and paused while someone streams. |
| SP5 | Same trust layer as video: paired devices only, TLS with the pinned key, device-bound short links, revocation within 15 s. Library access and age limits apply to both kinds. |
| SP5a | Photos (and later Songs) have no age rating, so rating-based age limits, "hide unrated" included, don't apply to them. Who sees them is decided by library access alone. |
| SP6 | **Photo location** (EXIF GPS) stays on the server and reaches clients only when the owner turns on "Show where photos were taken" (off by default). No online map tiles. |
| SP7 | **No online lookups in v1.** Music metadata comes from the files' own tags (ID3, Vorbis comments, MP4) and `cover.jpg` / `folder.jpg`. MusicBrainz and online cover art are off in v1. |
| SP8 | **RAW camera files:** the embedded preview only in v1. |
| SP9 | **"Download original"** for photos: allowed per device, off by default. Otherwise clients get a cached JPEG at the size they ask for (JPEG, not WebP: writing WebP would need libwebp, a new library, against SP3). HEIC is converted on the server for clients that can't show it. |
| SP6a | **Originals and location:** while "Show where photos were taken" is off, "Download original" sends JPEG originals with the location block removed from their EXIF (no re-encoding, other details kept). Other formats that record a location (HEIC and the rest) are refused with a clear message: "This photo records where it was taken. Turn on Show where photos were taken to download the original." Never a bare error code. |
| SP4a | **While someone streams:** background thumbnail making stops. A picture someone is looking at now is still made: it waits up to 2 s, then pictures are made one at a time at the lowest priority. |
| SP9a | **Who changes albums (phase 1):** only the administrator, on the dashboard in the browser on the server computer (the existing administration rule). Paired phones and TVs, the owner's too, browse albums but don't change them. Revisited with viewing profiles in phase 2's train 2B. |
| SP9b | **Folder albums** are one per folder of a library: two library folders that share a relative path (for example `2024/Trip` under two drives) are two albums, never merged. When their names clash, the owner sees each with its top folder's name after it ("2024/Trip · Photos drive"); everyone else sees the album folder's own name and the library folder's number ("Trip (1)", "Trip (2)"), never a part of a server path (SF-094). |
| SP10 | Songs play through ks-utility's `playback-engine`, on **the same player screen as films and series** (owner, 2026-11-30: “for songs use the same player we use for movies and series”): no separate now-playing screen; an album’s tracks are Previous and Next. Queue, shuffle, repeat, background service and notifications stay in the StreamFlix app (engine boundary). Direct play first; only formats a client can't play are converted to AAC with the bundled FFmpeg. Gapless where the engine supports it. |

## Photos

- Timeline by date taken, grouped by month, with a date scrubber; folders as albums; albums made on the server.
- Full-screen viewer: swipe or arrow keys, zoom, rotation from EXIF, details on request; slideshow on the TV and desktop.
- Phone videos in a photo folder play in place.
- Grids load page by page.

## Songs

- **Audio and video songs** (owner, 2026-11-30: “songs will have audio and video songs both”): a Songs library takes audio files and music-video files. A video song plays as video on the shared player with the song controls (queue, next, previous); an audio song uses the audio-only view with the cover.
- Browse by artist, album, song, folder or playlist; albums in disc and track order with their cover.
- Now playing with queue, shuffle, repeat, and resume where the song stopped.
- Phone: background play with lock-screen and notification controls (media session). TV: a now-playing screen. Desktop: media keys and menu-bar or tray controls.
- Playlists made on any paired device, kept on the server.

## Per platform

| Platform | Photos | Songs |
|---|---|---|
| Android phone | grid with pinch to resize; swipe viewer | media session, notification and lock-screen controls, background play |
| Google TV | D-pad grid, viewer, slideshow | now-playing screen; keeps playing on the home screen where Google TV allows |
| macOS, Windows client | grid, keyboard viewer, slideshow | media keys, menu-bar or tray controls |
| Browser on the server computer | grid and viewer | simple player |

## Not in scope

Face recognition and other machine-learning features; photo editing; maps with online tiles; lyrics; music streaming services; smart playlists and recommendations; uploading photos from the phone to the server (a later, separate decision).

## Acceptance criteria

1. A Photos library of 10,000 images scans without blocking playback; the first screen of thumbnails appears within 1 s on the home network.
2. HEIC photos from an iPhone show correctly on the Pixel, the TV and the Mac.
3. A Songs library shows artists and albums from the files' tags with covers; an album plays in track order.
4. On the Pixel, music keeps playing with the screen off and is controlled from the lock screen.
5. A revoked device can no longer load thumbnails, photos or songs, including an open song stream, within 15 s.
6. Unplugging the drive greys its photos and songs and deletes nothing; plugging it back restores them.
7. No GPS position reaches a client while the setting is off; no request leaves the home network for photos or songs.

Sizes and start-up stay within the suite's [performance budgets](https://github.com/kumasumit/ks-suite/blob/dev/specs/performance-budgets.md); English and Hindi strings for everything new.

## Version history

- 2026-11-29, Claude Opus 5.5 · medium: written from the approved design; approved by the owner with every recommended answer.
- 2026-11-29, Claude Opus 5.5 · medium: Photos moved into phase 1 by the owner; Songs stays after phase 2.
- 2026-11-29, Claude Opus 5.5 · medium: SP5a, age limits don't apply to Photos and Songs; library access decides.
- 2026-11-29, Claude Opus 5.5 · medium: SP9a, albums are changed only on the server computer's dashboard in phase 1; SP9b, folder albums are never merged across library folders.
- 2026-11-29, Claude Opus 5.5 · medium: SP9 serves cached JPEG instead of WebP, keeping SP3 (no new library).
- 2026-11-30, Claude Sonnet 5.5 · medium (ks-streamflix session): Songs moves to the DEV build after the 2026-11-30 release; the same player screen as films and series.
- 2026-11-30, Claude Sonnet 5.5 · medium (ks-streamflix session): Songs takes music videos too (owner).
- 2026-11-29, Claude Opus 5.5 · medium: SP6a, location removed from JPEG originals, other formats refused with a clear message; SP4a, on-screen pictures are still made while someone streams.
