---
type: Specification
title: Audio and subtitle choice on film and episode pages
description: "Approved by the owner on 2026-11-30: two buttons on a film or episode page open ks-utility's shared lists to choose the audio and subtitles playback starts with."
tags: [ui, android, google-tv, audio, subtitles]
---

# Audio and subtitle choice on film and episode pages

Owner’s approval (2026-11-30, “Approve episode page”, passed on by the orchestrator session): mockup `TvItemPageB.dc.html` on the [mockups canvas](https://claude.ai/artifact/Kr55isCixJtXkgEcA5fK6U). It replaces the sideways row of subtitle buttons.

## Video quality

Owner’s request (2026-11-30): the page names the video’s quality as labels: **SD, 720p HD, 1080p Full HD or 4K Ultra HD** (by width or height, so a wide film keeps its class), **HDR** when the video is HDR, and **Dolby Atmos** when a sound track carries it (ffprobe’s profile). `qualityLabels`; the server reads files again once after the update.

## What the page shows

- Two buttons: **“Audio: <current> ▾”** with a count badge (“2 tracks”, “1 track”) and **“Subtitles: <current> ▾”** with a count badge (“43 subtitles”).
- With no subtitles the button reads **“Subtitles: none”** and cannot take the focus.
- The details line also reads “… · 2 audio tracks · 43 subtitles”.

## Choosing

- OK opens the shared list component of ks-utility’s `playback-ui`: the audio list as mockup A (plain), the subtitle list as proposal B (grouped: Off, your languages, all languages A to Z).
- The choice is remembered and used when playback starts.
- All text in English and Hindi.

## State

**Built** (ks-utility `a5c9998`), not yet tried on a device.

- The choice is remembered per item on the device (`TrackMemory`); not carried to a series’ other episodes from the page. While watching, the player carries the chosen tracks to the next episode.
- The server converts with the chosen audio (`audioStreamIndex`); played directly, the player picks the track by its place in the file.
- The computer’s window shows a plain list of its own (it carries no player screen); the desktop client (flag A) does not use the audio choice when it plays a file directly.
- Played directly, the player lists the file’s own subtitles once (the server’s copies are left out) and picks the chosen one inside the file, by its place and language; a conversion uses the server’s files.
- The buttons wrap to the next line instead of being cut off, and the page scrolls.
