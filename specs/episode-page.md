---
type: Specification
title: Audio and subtitle choice on film and episode pages
description: "Approved by the owner on 2026-11-30, not built yet: two buttons on a film or episode page open ks-utility's shared lists to choose the audio and subtitles playback starts with."
tags: [ui, android, google-tv, audio, subtitles]
---

# Audio and subtitle choice on film and episode pages

Owner’s approval (2026-11-30, “Approve episode page”, passed on by the orchestrator session): mockup `TvItemPageB.dc.html` on the [mockups canvas](https://claude.ai/artifact/Kr55isCixJtXkgEcA5fK6U). It replaces the sideways row of subtitle buttons.

## What the page shows

- Two buttons: **“Audio: <current> ▾”** with a count badge (“2 tracks”, “1 track”) and **“Subtitles: <current> ▾”** with a count badge (“43 subtitles”).
- With no subtitles the button reads **“Subtitles: none”** and cannot take the focus.
- The details line also reads “… · 2 audio tracks · 43 subtitles”.

## Choosing

- OK opens the shared list component of ks-utility’s `playback-ui`: the audio list as mockup A (plain), the subtitle list as proposal B (grouped: Off, your languages, all languages A to Z).
- The choice is remembered and used when playback starts.
- All text in English and Hindi.

## State

Not built. It waits for ks-utility’s commit with the shared lists; StreamFlix then moves its pin and builds the page. To settle when building: whether a choice is remembered per item or also for a series’ other episodes.
