---
type: Playbook
title: Measurements and Jellyfin benchmark
description: "How phase 2 train 2E measures StreamFlix, and how the same figures are taken for Jellyfin on the same computer and media; results are filled in when the runs are made."
tags: [performance, benchmark, phase-2]
---

# Measurements and Jellyfin benchmark

For [train 2E](plan-phase2.md#train-2e-validation-measurements-and-clean-up). **No run has been made yet.** Figures are reported, never a pass or fail ([Recorded measurements](quality-budgets.md)). Jellyfin is a reference only: only its process figures and size on disk are read; no code, assets, text or API of it is used ([plan](media-server-plan.md)).

## Rules for a fair run

- The same computer, the same media folder, the same client device and network.
- One server running at a time, the other quit. No other heavy work; on mains power.
- Each server has scanned the library and finished its background work before the idle run.
- The owner starts and quits the servers and sets up Jellyfin's library; no session changes Jellyfin.
- Each figure is taken three times; the middle value is recorded.

## Tools

`scripts/measure.sh` (macOS) and `scripts/measure.ps1` (Windows) print one CSV line per run. The Windows script has not been run yet.

| Run | Command |
|---|---|
| Test library, 2,000 files (validation V19) | `scripts/measure.sh library <folder> 2000` |
| Idle, one hour | `scripts/measure.sh process "KS StreamFlix" 3600 sf-idle` and `... process jellyfin 3600 jf-idle` |
| One direct stream, 10 minutes | the same for 600 seconds while the client plays the film |
| One converted stream, 10 minutes | the same, with a film the client cannot play as it is; the encoder counts too (add a run with the pattern `ffmpeg`) |
| Installed size | `scripts/measure.sh size "/Applications/KS StreamFlix.app" sf-app` and the same for Jellyfin's app |

Scan time, start time and seek time are timed by hand from the same screen recording on the client: from "scan" to the last item shown, from OK on Play to the first picture, and from a 10-minute jump to the picture. StreamFlix's own test figures (`./gradlew check`) are not comparable with Jellyfin's and are not used here.

## Results

| Figure | StreamFlix | Jellyfin |
|---|---|---|
| Idle CPU, average % of one core | | |
| Idle memory, MB | | |
| Direct stream: CPU %, memory MB | | |
| Converted stream: CPU %, memory MB | | |
| Scan, 2,000 files | | |
| Start of playback, s | | |
| Seek, s | | |
| Installed size, MB | | |

Record the computer, both versions, the date and the media used with the results.
