---
type: Plan
title: Phase 2, everything else in the architecture review
description: "Approved by the owner on 2026-11-29: the scope, order and acceptance criteria of StreamFlix phase 2, built without stopping after the phase 1 release, in five tested release trains."
tags: [plan, phase-2, streamflix]
---

# Phase 2: everything else in the architecture review

**Status:** approved by the owner, 2026-11-29 ("Approve plan"; gate 1). Made by Claude Opus 5.5 · medium effort, 2026-11-29, in the KS-Suite orchestrator session. Source: the approved [architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j) (Technical review, Plan and Decisions tabs) and its [progress version](https://claude.ai/artifact/RKGJjsGiZkgV9PywCQCygR).

The owner's instruction (2026-11-29, to the ks-streamflix session): "after Photos is tested, approved and released in phase 1, work on all remaining work based on the architecture review in phase 2. Don't stop until all features and specs as described in the architecture review are built." Release gates don't change: each production release needs the owner's test and approval of the exact commit and platforms.

## Starts when

Phase 1, Photos included, is released to production. Songs is not in the review; the owner added it to phase 2 on 2026-11-30 (below).

## How it runs without stopping

- **Five release trains, one after another** (below). The session never waits between them: while the owner tests train N, the session works on train N+1.
- **Work for a later train lands on `dev` behind a build flag that is off** in that train's DEV build and in production. A train's flags turn on in its own DEV build. So the commit the owner tests and approves contains later work only as switched-off code, and no unreleased feature can reach users.
- Each train ends in one DEV candidate on all platforms, one consolidated report, the owner's test, the owner's approval and a release. Windows ships as beta until the owner's hands-on test (suite rule).
- The [fast DEV loop](https://github.com/kumasumit/ks-suite/blob/dev/specs/dev-loop.md) and the [performance budgets](https://github.com/kumasumit/ks-suite/blob/dev/specs/performance-budgets.md) apply throughout.
- The session escalates only real blockers: a licence choice, a security trade-off, missing hardware, or something this plan doesn't decide. Spec and architecture questions go to the orchestrator.

## Train 2A: secure playback and the desktop client

| Item | From the review |
|---|---|
| Pinned transport through ks-utility's `playback-engine` for every request (Android data source; desktop loopback proxy) | S3, P0 "pinning inside the engines" |
| `capabilities()` fed into the direct / remux / transcode choice; the engine's error codes used to re-request a conversion | S3, playback contract |
| **Separate Server and Client apps:** the current desktop app and its PROD identity become **StreamFlix Server** (no playback libraries); a new **StreamFlix** client for macOS and Windows on the libVLC engine, with its own identity; both install side by side | Packaging decision |
| The desktop client: pairing by PIN, home, details, player, Photos screens | Desktop client decision |
| **Skip intro, Skip recap and Next episode** as in [plan-skip-intro-next.md](plan-skip-intro-next.md) (owner, 2026-11-29); a Watch Next row on Google TV, media session and Picture-in-Picture on Android | Status table "missing"; owner's request |
| "Update to keep watching": apps already installed before the trust layer learn of the update only through their own built-in updater (GitHub releases), whose message says the update is needed to connect; no plain-HTTP or compatibility listener is added. New apps compare the server's API version (sent over TLS) with their own and say which side to update | Migration decision |

**Names and identities (orchestrator, 2026-11-30):**

| App | Name | macOS bundle ID | Windows | Code |
|---|---|---|---|---|
| Server (the current desktop app) | KS StreamFlix Server | `com.ks.streamflix`, unchanged (PROD identities never change) | the current MSI UpgradeCode, unchanged | `com.ks.streamflix.server` (existing) |
| Desktop client (new) | KS StreamFlix | `com.ks.streamflix.client` | a new UpgradeCode, made once and recorded in the spec | `com.ks.streamflix.client` |
| DEV builds | the same names with " DEV" | each ID with `.dev` | their own new UpgradeCodes | — |

Android and Google TV keep their IDs. One release tag (`mac-v…`, `windows-v…`, or plain `v…`) publishes both desktop apps with distinct file names (`…-server-macos-arm64.dmg`, `…-macos-arm64.dmg`), and each app's updater looks only for its own file. The rename to "KS StreamFlix Server" shows in the menu bar, the tray and the installer; its data folder and settings don't move.

**Accepted when:** every native client (Android, Google TV, macOS, Windows) plays direct, remuxed and converted media through the engine over the pinned connection, and refuses a server with another key on the first and every later request, ranges and HLS segments included. A server-only install has no playback library (installer size report). The desktop client plays Dolby and HDR as JaiPlayer does on the same Mac. Skip intro and Next episode meet the acceptance criteria of their own plan.

## Train 2B: profiles, pairing and several servers

| Item | From the review |
|---|---|
| **Viewing profiles:** users become profiles with the same IDs (history, continue watching and settings kept); optional profile PIN checked on the server with attempt limits; administrator separate | Profiles decision, migration |
| **QR pairing** on phones and desktops (server ID, addresses, 128-bit one-time secret, 5 minutes); PIN stays for TVs | Pairing decision, QR protocol |
| Device rename and per-device permissions (remote allowed, profiles, libraries) | S2 |
| **Several servers per client**, each with its own credential, endpoints and profiles | Several servers decision |
| Credentials and the server key in Keychain (macOS), DPAPI (Windows), Android Keystore | S1 remainder |
| Optional administration from the home network: off by default, its own strong credential over TLS, rate-limited, never remote | Admin decision |

**Accepted when:** a phone pairs by QR and the TV by PIN; a spent or expired QR code never pairs; selecting a profile can't widen access; history survives the migration from users; two servers switch without re-pairing; no key or credential is in a plain file.

## Train 2C: backup, restore and storage

| Item | From the review |
|---|---|
| **Backup and restore** (suite class B): `VACUUM INTO` daily and before every migration, 7 daily and 4 weekly, `.ksbackup` export; keys and credential hashes left out of automatic backups | Backup decision (left out of phase 1) |
| **Encrypted identity export** with a passphrase; restore onto another computer moves the server; a new instance number; clients refuse two live instances of one identity | Identity backup decision |
| Windows ↔ macOS migration with "Locate Drive" | Storage architecture |
| Real-drive validation: unplug, replug, drive-letter change, move between ports, on Mac and Windows | Validation plan |
| Network shares: the folder picker says they rely on the 6-hour rescan | Cross-platform server |
| The Windows installer offers a firewall rule for private networks, after asking | Local discovery |

**Accepted when:** back up, wipe and restore on the same and on another computer bring back libraries, history and profiles; without the passphrase, devices pair again; a restored copy and the old server running together are detected and refused by clients.

## Train 2D: remote access

| Item | From the review |
|---|---|
| **Native remote access (A0):** off by default; a separate remote listener (paired devices only, no admin, no setup); a wizard with router guidance; verification from a paired phone on mobile data; IPv6 and CGNAT checks that never say "works" without the outside test | S5 |
| Automatic home and away switching on signed endpoints, LAN first, pinned identity checked before any credential; bounded retries | Connectivity design |
| **Stop remote access** in the dashboard, menu bar and tray: closes the remote listener at once, local playback continues | Three listeners |
| **Optional browser remote (S6):** a plugin with acme4j for Let's Encrypt IP certificates or a DDNS name or the owner's domain; renews unattended | S6 |
| Threat fixes still open: trusted-proxy list for forwarded headers, a global cap and exponential lockout for sign-in and pairing, stream keys stripped from logs, a monthly dependency and FFmpeg CVE check | Threat review |
| A VPN guide (Tailscale, WireGuard), no SDK | Remote options |

**Accepted when:** a paired phone on mobile data plays through a forwarded port, and a server with another key at that address is refused; turning remote access off ends remote sessions within 15 s while home playback continues; a browser outside the home plays with a valid certificate that renews for a week unattended; UPnP stays off unless the owner turns it on.

## Train 2E: validation, measurements and clean-up

| Item | From the review |
|---|---|
| The whole validation plan, with evidence per line (J-PAKE, QR security, pinning in Media3 and libVLC, authenticated ranges and HLS, identity persistence and key rotation, revocation in every mode, dynamic IP, IPv6, encoders, licensing, macOS file watching, Windows drive identity, media identity after moves) | Validation plan |
| Measurements on the Mac and an old Windows laptop: idle and streaming CPU and memory, scan speed, transcode cost, start and seek times, installed sizes; the suite budgets confirmed | Performance tab, budgets |
| The benchmark against Jellyfin on the same Mac, TV and library, now that StreamFlix is complete as the review describes (owner's earlier decision) | Owner, 2026-11-29 |
| Outdated docs fixed (`CLAUDE.md`, `overview.md`, `media-server-plan.md`) | Outdated docs |
| Hardware decoding for conversions (VideoToolbox, D3D11VA) and HEVC output for clients that play it, if the measurements show a gain | Streaming order |

**Accepted when:** every validation line has evidence; every budget is met or the miss is explained; the Jellyfin comparison is recorded in `specs/benchmarks.md`; no doc contradicts the code.

## Decisions during the build (orchestrator, 2026-11-30)

| # | Question | Decision |
|---|---|---|
| B1 | Converted (HLS) playlists and segments can be fetched with the session ID alone | **Fix in 2A.** Every playlist and segment request needs the device credential, or a device-bound short link that expires, as direct streams do. A session ID alone is refused. This is a release blocker for the phase 1 security claim, so it is fixed on `dev` and goes in the next DEV candidate |
| B2 | When are the plain key files removed? | **In the release that turns on 2B's flag.** On first start, the key and credentials are moved to Keychain, DPAPI or Android Keystore and read back to check them; then the plain file is deleted. If the move fails, the plain file stays and the dashboard says so. Builds with the flag off keep the plain files |
| B3 | Restoring a kept (automatic) backup makes devices pair again | **Accepted, as planned:** automatic backups leave out keys and credential hashes. Before restoring, the restore screen says "Devices will need to pair again" and points to the encrypted identity export, which avoids that |
| B4 | DNS-01 or dynamic-DNS updating for browser remote | **No provider APIs in phase 2.** Use Let's Encrypt IP certificates, or a name the owner keeps up to date (router DDNS or their own domain) with HTTP-01. Before asking for a certificate, the server checks that the name resolves to its public address and gives a clear message if it doesn't. Provider APIs need their own decision later |
| B5 | Editing outdated sections of `CLAUDE.md` | **Yes,** as train 2E says. Only facts change (modules, FFmpeg, the Server and client split); the rules stay as they are |
| B6 | An in-app QR scanner (CameraX and ZXing)? | **Owner, 2026-11-30: "No QR for now".** PIN pairing on every device in phase 2. The QR code already built stays behind its own flag, off in every build, with no new library. Train 2B's acceptance becomes "a phone and the TV pair by PIN". QR is a later, separate decision |
| B7 | Where is the Windows firewall rule offered? | **Owner, 2026-11-30: the Server asks on first start.** It offers a rule for private networks only, behind Windows' administrator prompt. The installer template stays unchanged. Saying no is remembered, and the dashboard can offer it again |

## Faster release order (owner, 2026-11-30)

The owner asked to finish StreamFlix fast once ks-utility's work is done, and chose "Combine 2B–2D". Releases are now: **phase 1** (on ks-utility v0.22.0) → **2A** (with the shared player screen, `playback-ui`, [KS-Suite plan](https://github.com/kumasumit/ks-suite/blob/dev/specs/plan-playback-ui.md), replacing StreamFlix's own player screen) → **2B, 2C and 2D together** as one DEV candidate, one owner test and one release (flags B, C and D on together) → **2E**. Each train's acceptance criteria stay as written; the combined release must meet all three. Building order inside the combined release stays 2B, 2C, 2D.

## Order and why

2A first, because pinned playback closes the last P0 security item and the desktop client unblocks the Server/Client split. 2B next, because profiles and several servers change sign-in for every client and must land before remote access. 2C before 2D, so a server with remote access on can always be backed up and moved. 2E last, measuring the finished product.

## Added after the 2026-11-30 release (owner)

The owner: everything found tonight that isn’t a phase 1 fix is built after tonight’s release, all at once as part of phase 2.

1. **Songs** ([plan](plan-songs-photos.md), with SP10: songs on the same shared player screen). The first module is saved as a patch (songs-patches/). Needs ks-utility’s audio-only view (KS-Suite plan-playback-ui U21).
2. **MKV seek fix**: 22 files whose Cues are in a chained second SeekHead can’t be sought on Android and Google TV. Fixed in ks-utility’s playback-engine; the known-issue line comes out of the release notes once fixed.
3. The open phase 2 list items: TMDB match for same-named series (“Love”: the choice by audio language is in tonight’s build; on 2026-11-30 it found no sure match, so frames from the video show and no wrong poster), TMDB logo, a hint for episodes in a Movies library.
4. Anything from tonight’s hand test that doesn’t make tonight’s build: nothing so far (the Audio and Subtitles buttons with counts are in).
5. **Identify a title** (owner, 2026-11-30: “Love” goes to phase 2): a manual Identify / Fix match action (search TMDB, pick the title, fetch the details again); better matching for regional series (original language from the audio tracks, first-air year, read more TMDB result pages than the first); a TMDB id read from the folder name (“Name [tmdbid-12345]”).
6. **The Mac app installs its own updates** (owner, 2026-11-30): after the download is checked, the app replaces itself and opens again, with no dragging into Applications. Belongs in ks-utility’s desktop installer. Decided (owner, 2026-11-30): the app stays unsigned; macOS’s check applies to the first install only, and an update installed from within the app removes it (“the check should only be there for first time, next time, remove the check when it updates from within the app”).
7. **Make `PhotosFlowTest`’s waits robust on slow runners** (a timeout stopped the first Windows 1.5.2 release attempt on 2026-11-30).
8. **Phone player rotation** (owner, 2026-12-14 16:55: "On my Pixel phone it is always playing vertical ... it should auto rotate, or there should be option to change that"; mockup accepted: "Lets implement that"). Phone only; the Google TV app and the desktop apps are unchanged. Upright the picture stands on top in 16:9 with the title, episode and year below it and a Rotate and a Full screen button on the picture; sideways it fills the screen (system bars hidden, a swipe shows them) with a Lock rotation and an Exit full screen button; Back from a sideways screen that was upright before goes back to upright, and only then leaves the player. Settings, Playback, Screen rotation: Follow the phone (default), Landscape for video, Keep upright, remembered per OS user, with the hint "Phone's auto-rotate off? The rotate button still works." The Rotate button works with the system's auto-rotate off and is let go when the phone is turned to the asked orientation and away again. The generic part (screen, policy, Android helper, strings) is ks-utility's `playback-ui` ("Phone rotation" in its [playback-ui spec](https://github.com/kumasumit/ks-utility/blob/dev/specs/playback-ui.md)); here: the setting (`SettingKeys.SCREEN_ROTATION`, `RotationChoices`, `ScreenRotationSettings` in `ui/App.kt`, `PlatformHost.turnsWithPhone`), the details below the picture, and the wiring in `androidMain/.../PlayerScreen.kt` (the system bars stay while upright). The activity already handles `orientation|screenSize`, so a turn never rebuilds it: playback, position and Picture-in-Picture are untouched (the orientation is left alone while in the small window). Tests: ks-utility `RotationPolicyTest`, `PhoneRotationScreenTest`; here `ScreenRotationSettingTest`. Built on `dev`; checked on a device only by the device-test agent.

State on `dev`, 2026-12-01 ([Progress](progress.md)): items 1, 2, 5, 6 and 7 built; item 3 built except the TMDB logo.

## Not in phase 2

Linux or NAS server packages; a relay, NAT traversal or any StreamFlix cloud; Docker; a Windows service; Jellyfin API compatibility; combined libraries across servers. These are the review's "Don't build" list.

## For the owner to approve

The five trains, their order and acceptance criteria, and the way of working without stopping (later work behind switched-off build flags, one release per train with the owner's approval).

## Version history

- 2026-11-29, Claude Opus 5.5 · medium: first draft.
- 2026-11-29: approved by the owner.
- 2026-11-29, Claude Opus 5.5 · medium: train 2A takes Skip intro and Next episode (owner: "In phase 2").
- 2026-11-30, Claude Opus 5.5 · medium: names and identities of the Server and the desktop client.
- 2026-11-30, Claude Opus 5.5 · medium: decisions B1 to B5 during the build; B6 and B7 by the owner.
- 2026-11-30, Claude Sonnet 5.5 · medium (ks-streamflix session), text from the orchestrator: what the owner moved to after the 2026-11-30 release.
- 2026-11-30, Claude Opus 5.5 · medium: faster release order, 2B to 2D released together, 2A on the shared player screen (owner).
