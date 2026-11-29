---
type: Plan
title: Skip intro and Next episode
description: "Approved by the owner on 2026-11-29, for phase 2: Skip intro, Skip recap and Next episode buttons in StreamFlix, found from chapters or by comparing a season's episodes on the server, with no online service."
tags: [plan, playback, series, skip-intro, next-episode]
---

# Skip intro and Next episode

**Status:** approved by the owner, 2026-11-29; built in phase 2, train 2A (owner: "In phase 2"). Owner, 2026-11-29: "after photos is done, add option to add skip intro and next like we have in netflix", in ks-streamflix. Made by Claude Opus 5.5 · medium effort in the KS-Suite orchestrator session.

## What the viewer sees

- **Skip intro** and **Skip recap:** a button at the bottom right while the intro (or a "previously on" recap) plays. One press jumps to its end. It shows for the whole intro and fades after 8 s if unused, coming back when the controls are shown.
- **Next episode:** when the end credits start, a card at the bottom right shows the next episode with a 10-second countdown. It plays the next episode when the countdown ends; **Watch credits** cancels it. With no credits found, the card shows 20 s before the end.
- **Are you still watching?** after three episodes in a row with no remote, touch or key input, playback pauses at the next episode's start and asks.
- The next episode starts **after the intro** only if the viewer pressed Skip intro on the previous one (as most streaming services do); otherwise from the start.
- Settings, per profile: "Skip intros automatically" (off by default), "Play next episode automatically" (on by default).

## How intros and credits are found

All of it happens on the server, at low priority, after a scan and paused while someone streams. No online service and no intro database are used.

| Order | Source | When it applies |
|---|---|---|
| 1 | **Chapters** in the file (MKV, MP4) whose names mean intro, opening, recap, previously, credits, ending or preview, in English and Hindi | Whenever the file has them; read with the bundled FFmpeg |
| 2 | **Comparison across a season:** the server decodes the first 10 minutes and the last 8 minutes of each episode's audio to low-rate mono, makes a simple fingerprint (sound energy in frequency bands, every 0.1 s), and finds the segment of at least 15 s that repeats in two or more episodes of the same season. That segment is the intro (start) or the credits (end) | A season with at least 2 episodes; recomputed when an episode is added |
| 3 | **The owner's own marks:** in the dashboard, per episode or for a whole season ("intro from 0:58 to 2:28"), which override 1 and 2 | Any time |

- Each mark is stored with its source and a confidence. Only marks found in at least two episodes, or from chapters or the owner, are shown; a single unmatched guess shows no button.
- The fingerprinting is our own small code on FFmpeg's decoded audio, using no new library. Results live in the database, never in the media files.
- The CPU stays within the [performance budgets](https://github.com/kumasumit/ks-suite/blob/dev/specs/performance-budgets.md): one episode at a time, a few seconds each on the Mac.

## Per platform

| Platform | Skip intro | Next episode |
|---|---|---|
| Google TV | the button takes the focus when it appears, so OK skips; Back hides it | the card takes the focus; OK plays now, Back cancels |
| Android phone | tap | tap to play now; also in the media notification |
| macOS, Windows client (phase 2) | click, or the S key | click, or N |
| Browser on the server computer | click | click |

## Where it goes

The buttons are StreamFlix's player screens; the marks come from the server. The playback engine only seeks: no engine change is needed (engine boundary). Next episode already appears in the phase 2 plan (train 2A); this plan replaces that line with the full design.

## Acceptance criteria

1. On a season whose episodes share an intro, the intro is found in at least 9 of 10 episodes, within 2 s of where it really starts and ends.
2. On a file with an "Intro" chapter, the button uses the chapter's times.
3. Skip intro lands within 1 s after the intro's end, on the TV, the Pixel and the Mac.
4. With no intro found, no button appears.
5. The Next episode card appears at the credits, counts down 10 s and plays the next episode; Watch credits cancels it; the last episode of a series shows no card.
6. After three episodes with no input, StreamFlix asks "Are you still watching?" instead of playing on.
7. Detection never runs while someone is streaming, and a full season is analysed within the budgets.
8. The owner's marks in the dashboard override detected ones.
9. Every new text in English and Hindi.

## Not in scope

Online intro databases, skip buttons for films (no intro to share), ad detection, and a separate "skip credits" for the middle of an episode.

## For the owner to approve

The design above, and where it goes: right after Photos, before the phase 1 release, or as part of phase 2's train 2A.

## Version history

- 2026-11-29, Claude Opus 5.5 · medium: first draft.
- 2026-11-29: approved by the owner, for phase 2's train 2A.
