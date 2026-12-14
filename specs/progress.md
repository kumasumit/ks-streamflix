---
type: Plan
title: Progress
description: The checkpoint of KS StreamFlix - production version, what is unreleased, what is left to adopt and the next action.
tags: [plan, progress, tracker]
---

# Progress

Updated 2026-12-15. How it is kept: KS-Suite [working method](https://github.com/kumasumit/ks-suite/blob/dev/specs/working-method.md#checkpoints).

## Checkpoint, 2026-12-15 (01:15 IST): 1.11.0 release candidate `cfecc47` (SF-102, SF-103 fixed; DEV build and every device pass green)

**Release candidate: `dev` at `cfecc47`** (plus this docs commit). It replaces `271aaa8`: the independent review of REV-06/07 found two problems in it, both fixed here with regression tests. Approvals: owner D43 (2026-12-14 20:04 IST) for all platforms if every automated test and device pass is green, Windows leaves Beta; owner decision: SF-096 stays in 1.11.0 (D46).

- **SF-102 (documents, AST-049, was P1):** one stalled parser made every document queued behind it time out and be saved as failed for good. Now the time limit counts from the start of the read, a thread that ignores the cancel is abandoned after a short grace and replaced (at most two, then reading pauses and is logged), a read given up for time is saved as `TIMED_OUT` and read again at the next scan, `DocumentIndex.VERSION` is 2, and `close()` stops the scan before the reader. Tests: `ExtractionTimeoutTest`, `DocumentIndexStallTest` (`// issue: SF-102`).
- **SF-103 (update checks, AST-050, was P2):** a failed automatic update check no longer blocks the next one for a day; it is tried again after an hour, the daily time is saved only for a check that got an answer, and a failed manual check never delays the automatic ones. Tests in `GitHubUpdaterTest` (`// issue: SF-103`).
- **Independent re-review of `cfecc47`:** SF-102 and SF-103 accepted, nothing release-blocking; its P3 findings are listed in `issues.md`, "Open items for the next release".
- **Checks:** `scripts/prepush.sh` passed (201 s); CI phase 2 (flags on, playback included) green on `cfecc47` after one re-run (the Windows job's `ClientFlowTest.playsDirectRemuxedAndConvertedThroughTheEngineOnThePinnedKeyOnly` timed out waiting for playing once, passed on the re-run; no code change touched playback); macOS runner jobs were queued or cancelled for lack of a hosted runner and re-run.
- **DEV build (Release run [49363309148](https://github.com/kumasumit/ks-streamflix/actions/runs/49363309148), `1.11.0-dev+cfecc47`, platform all):** every job green after the macOS re-run; Publish skipped (rehearsal).
- **Google TV (Lumio, `DEVICES=tv NO_PIXEL=1`, `ONLY=home,crawl,docs,pdf,hindi,profile`, DEV server from source):** 21 PASS, no FAIL (documents TXT/MD/CSV/DOCX preview, locked PDF, PDF page indicator, toolbar and Go to page, profile drop-down, Hindi crawl).
- **Mac:** DEV server and client `.dmg` of this build installed in `~/Applications/aiDevTest`; the seeded headless DEV server answered `1.11.0-dev+cfecc47`, `dev: true`, `setupNeeded: false`, TLS only (plain HTTP refused); the DEV client paired by `--dev-pair` and saved its token. Both stopped. No hand click-through of Settings.
- **Windows (`Sumit-PC`):** `scripts/windows/sf-checks.ps1` on the DEV `.msi` files of `cfecc47`, `VERDICT=PASS`; production KS StreamFlix Server 1.10.0 unchanged (product code, PIDs, 6 firewall rules).
- **SF-096 (Settings and profile drop-downs, Hindi profile names):** on the TV by the device round (screens seen, English and Hindi); on Mac and Windows only by the automated Compose desktop tests `SettingsDropDownTest` (6) and `SettingsProfileSwitchTest` (2) plus the server's `ProfilesTest` and `DisplayNamesCompatTest`; no hand click-through on either computer.
- Pixel: not used (D43: the TV only).

**Next (not 1.11.0):** D48 as in the checkpoint below; the open items of `issues.md`.

## Checkpoint, 2026-12-15 (00:15 IST): 1.11.0 release candidate `271aaa8` (DEV build and every device pass green)

**Release candidate: `dev` at `271aaa8`** plus harness-only commits (`scripts/device-round/`). Approvals: owner D43 (2026-12-14 20:04 IST, ks-suite-private `decisions.md`): production for all platforms if every automated test and device pass is green; Windows leaves Beta (`platformStatus: {}`, README). Owner decision (2026-12-14 after 23:00): **SF-096 (Settings drop-downs, profile drop-down, Hindi profile names) stays in 1.11.0**. The owner clicks the `production` environment; sessions never do.

- **ks-utility v0.30.0** (`d1cb35e`): moved by the bump workflow itself (run 49313743848, `chore: move ks-utility to v0.30.0` by `github-actions[bot]`, tests passed before it pushed; this verified the AST-018 dispatch). `release.yml` calls ks-utility's workflow at `@main` (`d08fb43`). The full `check` (playback engine reading Matroska SeekHeads through media-core included) passed in the bump run and in `scripts/prepush.sh` (245 s) on the final commit.
- **DEV build (Release run [49348846865](https://github.com/kumasumit/ks-streamflix/actions/runs/49348846865), `1.11.0-dev+271aaa8`, platform all):** every job green (Version, Android and Google TV, Windows, macOS arm64 after one re-run of the failed job: no hosted macOS runner at the first try, then Verify release and Android, Draft release). CI on `271aaa8`: Linux, Windows and macOS green. The DEV artifacts carry no `SHA256SUMS` (DEV builds publish none): the Windows `.msi` hashes were identical in `dev-windows` and `dev-release-files`, and the APKs installed on the TV are the hashes of `dev-release-files`.
- **Google TV (Lumio, `DEVICES=tv NO_PIXEL=1`, DEV server from source at `271aaa8`):** 21 PASS, 1 SKIP (`settings-rotation`: phone only) and 2 FAIL in the first run, both in the check scripts and not the app: the Language drop-down's list is a separate popup window (`mCurrentFocus` "Pop-Up Window") and the focus guard withheld every key while it was open (`crawl-hi`, `focus-guard`). The guard now accepts the popup when the app is the resumed activity, and a new check `profile-dropdown` (SF-096) was added; rerun `ONLY=profile,hindi`: `profile-dropdown` PASS (dev-owner, dev-kid with lock, dev-viewer with check; Back closes unchanged), `crawl-hi` PASS (Settings in Hindi with drop-downs), logcat PASS, no guard line. Screenshots in `build/device-round/20261214-230751/` and `20261214-232737/`.
- **Pixel:** not used tonight (D43: the TV only). The last Pixel round was on `142b9e9` (24 PASS, 2 FAIL at the end: the launcher took the focus after the Hindi step); it is not a round on the release build.
- **Mac:** `scripts/install-dev-mac.sh` installed the DEV server and client `.dmg` of this build into `~/Applications/aiDevTest`; the DEV server (seeded, headless) answered `1.11.0-dev+271aaa8`, `dev: true`, TLS server ID, no plain HTTP on the network port, owner sees both libraries with folders, the viewer's library answer holds no folder path (SF-088); the DEV client paired by `--dev-pair` and showed Home in Hindi with the "My Media" tiles and the profile button. The Settings and profile drop-down screens on the Mac were not driven by hand (computer-use approval was refused during the scheduled run); the desktop tests `SettingsDropDownTest` and `SettingsProfileSwitchTest` ran in `check`. Both DEV apps stopped.
- **Windows (`Sumit-PC`):** `scripts/windows/sf-checks.ps1` PASS on `30da762` (neon, 22:10 IST) and again on the DEV `.msi` files of `271aaa8` (2026-12-15 00:01 IST, `win-test.mjs run-ui-task ... highest`, `VERDICT=PASS EXIT=0`, hashes equal to the run's artifacts): server and client install and uninstall cleanly, firewall rules, bundled FFmpeg, seeded DEV server on its own port with TLS and no plain HTTP, the viewer is sent no folder path, the DEV client paired by the pair file and showed Home. The production KS StreamFlix Server 1.10.0 (version, product code, processes, firewall rules) was unchanged.
- **SF-096 on the desktop (Mac and Windows share one Compose screen):** no hand click-through was done on either computer. Covered by the Compose desktop UI tests, all marked `// issue: SF-096`: `SettingsDropDownTest` (6 tests: a drop-down opens on the chosen item and OK picks, saves and returns the focus; Back closes it unchanged; a long list scrolls; the profile drop-down shows Hindi names, the lock, the Kids label and no Manage profiles for a viewer; the owner has Manage profiles last; labels and drop-downs fit at small sizes and large text) and `SettingsProfileSwitchTest` (2 tests: a PIN profile switches from Settings only with the right PIN and Back leaves Settings unchanged; the shown name falls back to the main name), plus the server tests `ProfilesTest` and `DisplayNamesCompatTest`. They ran in `check` (prepush, macOS) and in CI's Windows job on `271aaa8`, and the 8 client tests were run alone against `271aaa8` (all pass). On the TV the screens were seen on the device in English and Hindi.
- **`ad1c63a` on top of `271aaa8`:** only the device round's script, the spec and these notes; no app code.

**Next (not 1.11.0):** owner decision D48 (2026-12-15 00:05 IST): StreamFlix DEV builds package only the Mac and Windows servers by default, with an opt-in workflow input `desktop-client: true` (for desktop-client changes and the final pre-release DEV round); production tag releases keep Server and Desktop Client. Its own task after 1.11.0.

## Checkpoint, 2026-12-14 (22:10 IST): 1.11.0 DEV Windows pass (`Sumit-PC`); `SF-096` and `platformStatus: {}` on `dev`

- **Code integrated on `dev` (`30da762`, pinned to `ks-utility v0.30.0`, release caller `@main`):**
  - `c7fd0c0`: Settings choices as drop-downs, profile drop-down with PIN gate, Kids label, Manage profiles, and Hindi profile names (`SF-096`).
  - `30da762`: added `"platformStatus": {}` to `ks-suite.json` (AST-006 rule for Windows Beta graduation) and `scripts/windows/sf-checks.ps1` (AST-008 status producer; fixed `GET /api/v1/libraries?include=photos&include=songs&include=musicVideos&include=documents` query in follow-up commit).
  - `./scripts/prepush.sh` passed (`178 s`).
- **DEV release rehearsal (`49331981401`, `1.11.0-dev+30da762`):**
  - **Android & Google TV:** built cleanly (`success`).
  - **Windows (`Sumit-PC` via `win-test.mjs run-ui-task`):** **VERDICT=PASS (EXIT=0)** on `ks-streamflix-dev-1.11.0-dev+30da762-server-windows-x64.msi` + `ks-streamflix-dev-1.11.0-dev+30da762-windows-x64.msi`. Verified DEV server MSI install, firewall rules (TCP/UDP LocalSubnet), bundled FFmpeg, seeded server TLS + no plain HTTP, owner sees `PC Movies` (1 item), `PC Songs` (1 item), `PC Photos` (5 items), viewer SF-088 folder-path hiding, browser home page, DEV client install & paired window (`client.png` shows `Sumit-PC DEV` with all three libraries), clean uninstall of both DEV MSIs, and production `KS StreamFlix Server 1.10.0` untouched.
  - **Pending before 1.11.0 production click:** hosted `macos-15` runner in `49331981401` (re-queued after runner shortage), Mac DEV check, and Google TV overnight `device-round.sh` (`DEVICES=tv NO_PIXEL=1`; `adb connect 192.168.1.7:5555` returned `Operation not permitted` from this session).

## Checkpoint, 2026-12-13: 1.9.0 and 1.10.0 released; all 4 devices clean on production 1.10.0

Windows hands-on pass: 2026-12-13 (Sumit-PC verified on production `v1.10.0`; Windows graduated out of beta on 2026-12-08 owner approval).

**Latest production release: `v1.10.0`** (released 2026-12-13 04:12 UTC from `3992694`, ks-utility v0.26.0, run [49060421829](https://github.com/kumasumit/ks-streamflix/actions/runs/49060421829), all four platforms — Android, Google TV, macOS arm64, Windows x64 — owner approved and verified against `SHA256SUMS`). `dev` and `main` are aligned at `3992694`.

**What shipped in `v1.9.0` (`f212615`, run [49000576715](https://github.com/kumasumit/ks-streamflix/actions/runs/49000576715)):**
- **SF-069 (`NameParser`):** recognises `S1 - EP03`, `S2 Finale - EP05`, `Season 2 Episode 3`, episode-only names in season folders, and flat multi-season folders (verified with *Family Kirana Store* 15 episodes across S1–S3).
- **SF-070 (TMDB & local artwork):** switched default TMDB API host from `api.themoviedb.org` (reset on Airtel India) to `api.tmdb.org` with fallback; non-404 HTTP errors no longer cache empty for 6 months; empty misses clear on settings save; `local-metadata` maps episode `<stem>-thumb` to `BACKDROP` so it never overrides series posters (verified live on Windows Server with real TMDB posters for *Family Kirana Store* and *Slow Horses*).
- **SF-071 (card shapes & layouts):** 2:3 portrait posters for movies/series, 16:9 stills for episodes, 1:1 squares for photos/songs/music videos/documents; **Grid | List** layout switcher on library/series headers and **Settings → Appearance → Layout**; per-season tabs (`Season 1 (5)`, `Season 2 (5)`, `Season 3 (5)`) on `SeriesScreen`.
- **My Media & expanded library kinds:** Home screen **My Media** row showing each library's name and kind; server **Kind** dropdown expanded to `Movies`, `Series`, `Photos`, `Songs`, `Music Videos`, and `Documents & Files` (English & Hindi).

**What shipped in `v1.10.0` (`3992694`, run [49060421829](https://github.com/kumasumit/ks-streamflix/actions/runs/49060421829)):**
- **Profile pictures / avatars (`Avatars.kt`, `ProfilesApi.avatar`):** JPEG/PNG/WebP uploads (max 5 MB, EXIF-rotated upright, center-cropped to 256×256 metadata-free JPEG) + 8 built-in color presets + remove; bound to `user.createdAt` so reused IDs never inherit old avatars; preserved in `UsersPlugin.storedData` backups; served under `DEVICE_AUTH` (allowed profiles only, works before selecting a profile, opened to remote via `openToRemote`) and `SESSION_AUTH` with `ETag` / `304` / `immutable` caching.
- **`/plugins/users` dashboard UX:** compact collapsible `<details>` cards for profiles and paired devices with circular avatar thumbnails and status pills, delete confirmation (`return confirm(...)`), `"All libraries"` checkbox sync JS, green `?saved=...` banners, `localStorage.theme` sync, hardened CSP (`img-src 'self'`, `form-action 'self'`, `frame-ancestors 'none'`), English & Hindi.
- **Client profile picker (`App.kt`):** upgraded `ProfilesScreen` to responsive circular avatar cards with lock badges, TV D-pad focus ring & scale, and active profile avatars on Home, PIN prompt, and Settings.
- **Dashboard cleanup (`c68c0cc`):** **Photo timeline** link on the home dashboard is hidden unless at least one `PHOTOS` library exists.

**Devices now (2026-12-13, verified — zero DEV builds, zero desktop clients):**
- **Windows (`Sumit-PC`, `ssh win-test` → `kumar@192.168.1.11`):** `KS StreamFlix Server 1.10.0` running on `192.168.1.11:8742` (`dev: false`). Desktop client uninstalled (owner preference: desktop servers only on Windows & Mac).
- **Mac (`Kumars-Air`):** `/Applications/KS StreamFlix Server.app` `1.10.0` only (desktop client removed).
- **Lumio Google TV (`192.168.1.7:5555`):** `com.ks.streamflix` `1.10.0` (`versionCode=1000011000`); `com.ks.streamflix.dev` removed.
- **Google Pixel (`192.168.1.5`, Wireless Debugging paired with this Mac):** `com.ks.streamflix` `1.10.0` (`versionCode=11000`).

**Next / still open:** SF-057, SF-062 to SF-066, SF-068 (carried over from 2026-12-07); drop `windows: beta` from `ks-suite.json` and release notes (owner decision 2026-12-08); remaining KS HomeHub scope (protected offline downloads, rename — [plan-homehub.md](plan-homehub.md)); firewall rule deduplication on Windows MSI upgrade & Start-at-login check.

## Checkpoint, 2026-12-07: 1.8.2 released

**Released 2026-12-07 10:33 UTC** from `0e10681` (tag `v1.8.2`, ks-utility v0.26.0) on Android, Google TV, macOS and Windows (**Beta**), trains A and B, QR off; the owner approved PR [#7](https://github.com/kumasumit/ks-streamflix/pull/7) and the production run [47745923456](https://github.com/kumasumit/ks-streamflix/actions/runs/47745923456). Checked after publishing: `SHA256SUMS` matches GitHub's digests for all six installers, both APKs are signed with the same key as 1.7.0 and report 1.8.2, the release is Latest, the notes name ks-utility v0.26.0 and mark both Windows apps Beta.

**1.8.0 and 1.8.1** are tags with no release: the server `.msi` could not be uninstalled (SF-061: firewall delete rows scheduled before InstallInitialize, error 2762). The tags stay.

**Next round:** SF-057, SF-062 to SF-066, SF-068; SF-067 belongs to ks-utility (`release-verify` log on failure). Read the CI result of every push to `dev`: the Windows job was red from SF-033 until SF-061 and nobody read it. Still owed: hand-over notes (skills list, `responsive-compose-desktop` lessons).

## Checkpoint, 2026-12-05: theme choice on `dev` (next MINOR, 1.7.0)

Suite rule (owner, 2026-12-04), spec [theme](theme.md). **Covered:** the phone and Google TV apps and the macOS and Windows apps (they share one Compose screen: Settings, Appearance, Theme: System default, Light, Dark; a focusable row on TV), and the server's browser home page (radio buttons, kept per browser; follows `prefers-color-scheme` itself because the server does not serve ks-utility's TypeScript). **Not covered:** the server's other admin pages (their security policy forbids scripts; they follow the browser's light or dark) and the Windows and macOS title bar. Logic from ks-utility v0.24.0 (`utility-theme`), pin moved by the automatic bump. Google TV is no longer forced dark (System default follows the TV, which is dark).

**Checked:** `./gradlew check` and both Android debug builds locally; `ThemeChoiceTest`, `WebPluginTest`. Emulators: Google TV (Light, Dark, System default following `cmd uimode night` live, choice kept after a restart) and phone (Dark and Hindi labels fit); browser (Dark, Light, kept after reload). **Not checked:** the macOS and Windows windows by eye (the sign-in could not be driven from here); a real Pixel and TV.

## Next, from 2026-12-05 (orchestrator)

- **1.7.0 released 2026-12-05** on Android, Google TV, macOS and Windows (Beta) from `ec26dc4` on ks-utility v0.24.0 (the first Android and Google TV runs lost the Gradle plugin download; re-running the failed jobs fixed it, no tag moved). Move to ks-utility v0.25.0 the same day (bump workflow).
- **Old installers stay on disk (for tomorrow):** `GitHubUpdater` empties its download folder (desktop: the `java.io.tmpdir` folder; Android: `cacheDir/updates`) only before the next download, so the last installer stays. After the move to the tag that holds ks-utility KU-037 (`AppUpdate.removeInstalledDownloads(dir, current)`, on ks-utility `dev` `fd338d0`, in tomorrow's tag), call it once at start with `installer.downloadDir()` and the running version, on every platform that downloads. Give it an issue ID in `specs/issues.md` and a regression test (`// issue:`), and ship it in the next release. An updater change: full lane.
- **`Why.QUARANTINE_REMAINS` (for tomorrow, ks-utility KU-038, `35bb707`, in tomorrow's tag):** when the quarantine cannot be stripped, the update goes to the hand-off. Today `DesktopUpdates.kt` (line 34) uses only `Handed.how` and never reads `Handed.why`, so StreamFlix maps no `Why` yet: after the move to that tag, map `result.why` to a message for the hand-off, with the new case in English and Hindi (`en.json`, `hi.json`), and a test. Check the shared `common.*` catalogue for a ready text first. Same issue ID and release as the cleanup above.

## Checkpoint, 2026-12-04: 1.6.0 released

**Released 2026-12-04** from `2e0e22c` (on ks-utility v0.23.1, `954810d`), on all four platforms; the owner approved each production run ("Approve all platforms"). Tags `android-v1.6.0`, `google-tv-v1.6.0`, `mac-v1.6.0` and `windows-v1.6.0` (Windows **Beta**: not tried by hand on a real machine); runs [47243889713](https://github.com/kumasumit/ks-streamflix/actions/runs/47243889713), [47243929249](https://github.com/kumasumit/ks-streamflix/actions/runs/47243929249), [47243973900](https://github.com/kumasumit/ks-streamflix/actions/runs/47243973900), [47244022137](https://github.com/kumasumit/ks-streamflix/actions/runs/47244022137). Each release has its files and `SHA256SUMS` (the Mac and Windows ones also `SHA256SUMS.sig`); the Android files are signed with the suite’s key. Release pull request [#3](https://github.com/kumasumit/ks-streamflix/pull/3) is merged (`main` fast-forwarded from `dfdc71f` to `2e0e22c`).

**Candidate tested:** `4d16d23` (DEV run [47236803512](https://github.com/kumasumit/ks-streamflix/actions/runs/47236803512)); the release commit adds only the pin’s name (the tag, the same commit), the `@main` release caller and docs. Before the tags, CI and CI phase 2 were green on `2e0e22c` (phase 2 on its second attempt: the first lost the Gradle plugin download while GitHub Actions had an incident).

**What 1.6.0 holds, since 1.5.1:** reconnect after a server address change ([spec](reconnect.md)); Songs ([plan](plan-songs-photos.md)): Stopped-at positions, tag titles and TMDB names on cards, the cover on the lock screen, ALAC as AAC for browsers, a song opens in the player with artist and album; cards wrap after a dot, underscore or hyphen; an episode with no numbers shows its title alone; TMDB Fix match; and from ks-utility the shared Fit/Fill button with the TV remote, calls pause playback, media keys, controls clear of system bars, subtitles keep their size in Fill, the MediaTek VP9 green line covered, a loading state instead of a black picture after Home on the TV, edge swipes, MKV seek fixes. The Mac app installs signed updates itself from the release after 1.6.0.

**For the owner’s hands (not proven by automated tests or emulators):** the Mac window by eye; the Pixel’s headphone, Bluetooth and screen-off checks and a real call; a real Windows machine; the Mac self-update, first tryable with the release after 1.6.0.

**Next:** nothing planned. Work starts from `dev` after `main`’s `2e0e22c`; the production pin is v0.23.1.

## Checkpoint, 2026-12-01 evening: next build 2026-12-02

Owner, 2026-12-01: the next DEV build is made on 2026-12-02, with all fixes in one build. On `dev` after the candidate `2a9312a` there is code **in no DEV build and on no device**.

**Going into that build:**
1. **Reconnect** ([spec](reconnect.md), done on `dev`, automated tests only): a paired app finds its server at a new address over the pinned key; after five tries it shows “Unable to connect to *server name*. Pair again with PIN.”; a revoked device goes straight to pairing.
2. **ks-utility’s one batch commit** (not sent yet): pin it once and remove StreamFlix’s own Fit button, so the shared Fit/Fill button is the only one.

**TV round on `2a9312a` (Lumio, Google TV DEV build [46688517282](https://github.com/kumasumit/ks-streamflix/actions/runs/46688517282), server: the Mac’s installed DEV `66d87e0`), passed:** pairing by PIN; Home leaves a film paused; the remote’s play/pause; “The Vvaan” sought, 50 minutes ahead included; the subtitle above the seek bar; the Sound panel; “Audio · 1 track”; a 5.1 AAC film on the TV’s speakers (no external surround system tried); songs with Play/Pause, Next, Previous, repeat and Back to the same row; the four 4K music videos played at 3840 wide by `c2.mtk.vp9.decoder`, no dropped frames, not converted. Fit/Fill is there for films and music videos.

**Open, not planned for that build:**
- For ks-utility: in Fill the subtitle grows and crowds the seek bar.
- A thin green line at the bottom right of the two 3840×2026 videos in TV screenshots (source frames clean; most likely the TV’s decoder; not confirmed by eye). **To do 2026-12-02:** JaiPlayer, as the orchestrator reports, played KALYANI on the same TV with a 3840×2026 crop, no dropped frames and no line in three screenshots, so it may be StreamFlix’s own or intermittent. Compare StreamFlix’s SurfaceView for that file with JaiPlayer’s (`dumpsys SurfaceFlinger`: `sourceCrop`, `geomBufferSize`, `geomContentCrop`) and record the result; ks-utility’s `49b7c19` is reported to cover the bottom rows either way.
- The phone’s lock screen shows no cover; a home card names an episode from its file; one unexplained pause on the Pixel (not repeated).
- **Mac:** its window was not opened by hand (Songs library with real folders and Hindi names, “Fix match” with the real TMDB, the Settings screen’s last button, the film-library hint); the installed DEV app is still `66d87e0`; self-update can only be tried with the release after 1.6.0; the “Test album (covers)” library added to the DEV data for testing can be removed.
- Hand checks left on the Pixel: finger swipes to the app switcher and Home, headphone unplug, 15 minutes with the screen off then swipe away.

## Checkpoint, 2026-12-01: the phase 2 candidate for 1.6.0

On `dev`, on ks-utility `68c0a27` (untagged; its release workflow called at `@dev`), **nothing released, nothing tagged**. The DEV build and the open release pull request carry the exact commit. Before a release: the owner’s hand test and approval, ks-utility tagged, the pin and the caller moved to the tag and `@main`.

**In it:**
- **Songs** ([plan](plan-songs-photos.md)): a library kind “Songs” (audio and music videos; apps and servers from before see none), albums, artists, songs, folders, covers, each user’s playlists, browser playback. On phone and TV they play on the shared player: cover, artist and album, the queue, Previous and Next, repeat (off, all, one), Shuffle on the lists. **Phone:** songs go on with the screen off or the app hidden, with notification, lock-screen and headset controls.
- **TMDB:** a “Fix match” page; a TMDB id in a folder or file name; a series also chosen by its folder’s year, from up to three pages of answers. A film library with files named like episodes says to use a Series library.
- **Leaving a video on Android** (U2g): after Home, the app switcher or anything that takes the app off the screen it stays paused; only the notification shade resumes. The switcher is told by Android’s `ACTION_CLOSE_SYSTEM_DIALOGS` (`recentapps`, `homekey`), as in JaiPlayer.
- **From ks-utility:** MKV files with a chained SeekHead can be sought; a video that can’t be sought says so; the TV Sound panel’s overlap.
- Desktop window: Settings uses the whole window. CI runs for pushes to `dev` only.
- **Mac self-update:** an update from a signed release replaces the app and opens it again (ks-utility’s signed updates; the release caller passes `KS_UPDATE_KEY`). An unsigned release is opened as before; an update that can’t be verified is refused. 1.6.0 itself is installed by dragging; the version after it is the first to install itself. The self-update is checked by automated tests only. ks-utility’s TV resume hint doesn’t show in this app: Resume is chosen on the film’s page, so the player never asks.

**Checked (automated and emulators, 2026-12-01; the emulator rounds on ks-utility `2005638`):** `./gradlew check` (flags off and A to E on, at `fae0a69`), `ks-suite-check --rehearsal`. **Phone emulator** (API 36, gesture navigation): songs through an album with the app hidden and the screen off, media keys, the media notification, the end of the queue ending the service; shade, volume key, Recents and Home on a video. **Google TV, 55 inch:** pairing, films, a chained-SeekHead MKV sought, an MKV without an index saying it can’t be skipped, a series moving to its next episode, focus on return, photos, songs with the remote (queue, Previous, repeat one). **Google TV, 32, 43, 50, 65, 75, 85 and 100 inch:** home, songs list, album, song player, episode page and player, Home pausing the video, Settings (not captured at 43 inch); no crash. The 85 inch emulator had been left with a density override; it was reset and that size run again. **Mac:** the packaged 1.6.0 DEV app started headless: songs, covers, direct song playback, bundled FFmpeg, “Fix match” page; browser pages on the development server, a song playing in the browser.

**Re-check on ks-utility `68c0a27` (candidate `66d87e0`, 2026-12-01, DEV build [46577147314](https://github.com/kumasumit/ks-streamflix/actions/runs/46577147314), all four builds):** **TV 55 inch:** a two-line subtitle above the seek bar with the controls showing and at the bottom without them (English and Hindi), songs through an album, a chained-SeekHead MKV sought, the MKV without an index playing, no crash. **TV 32 and 100 inch:** the subtitle with the controls showing, English and Hindi. **TV 43, 50, 65, 75 and 85 inch:** pairing, an episode and an album played. Every TV emulator at its own density and font size 1.0 (some had been left changed; the morning’s 43 inch run was one). **Phone:** songs with the app hidden and the screen off; Play, Pause, Next and Previous through the media session with the screen off; shade, volume key, Recents and Home on a video.

**Not proven by this:** see the hand-test list below. **Not built:** TMDB’s logo (its official file is a download the owner must allow); the lists don’t show a song’s resume position; home-screen song cards show file names; a format a browser can’t play (ALAC) is not converted.

**New candidate `daf28d9` (ks-utility `34f59e9`, DEV build [46681119030](https://github.com/kumasumit/ks-streamflix/actions/runs/46681119030), all four builds):** an item with one audio track shows “Audio · 1 track” and “Track 1”, naming no language (the owner’s song files tag Hindi audio as English). The only change is the pin; `./gradlew check` (flags off and A to E on) and `ks-suite-check --rehearsal` passed. **Not tried on a device or emulator:** the Pixel round below ran on `66d87e0`.

**Newest candidate `2a9312a` (ks-utility `0d6f2df`, DEV build [46688517282](https://github.com/kumasumit/ks-streamflix/actions/runs/46688517282), all four builds green; CI and CI phase 2 green):** over `daf28d9`, a phone drag starting at the top or bottom edge (the system’s Home, app switcher and shade gestures) changes no volume, brightness or position, and picture-in-picture shows no gesture bar. The only change is the pin; `./gradlew check` (flags off and A to E on) and `ks-suite-check --rehearsal` passed. **Not tried on a device or emulator.**

### Pixel round, 2026-12-01 evening (`66d87e0`, DEV build [46577147314](https://github.com/kumasumit/ks-streamflix/actions/runs/46577147314))

On the Pixel 11 beside production 1.3.1, with the installed Mac DEV 1.6.0 as the server (real DEV data; two Songs libraries added, one a test album made from the owner’s songs). **Passed:** TMDB posters; “The Vvaan” sought to 50%, back to 20%, on to 80%, and resumed; the app switcher and Home (sent as system keys) left a video paused; the notification shade paused it and it resumed; an album with the screen off, changing songs by itself, media keys, and the lock screen’s Next, Previous, Pause and Play; the song screen upright and sideways with a cover; an incoming call paused a song. **4K:** the four VP9 3840-wide music videos played and sought (no dropped frames in three, one frame and a 1 s gap after a seek in one), all **converted by the server to 1080p H.264** because the screen limits the height ([playback engine](playback-engine.md)); the Pixel’s 4K decoder was not exercised.

**Seen, not changed:** the lock screen controls show no cover; a home card names an episode from its file although TMDB has the title (as in 1.5.1); the app does not follow a server to a new network address by itself; one song stopped 3 s after the app’s start, not repeated in four more starts (cause unknown). Test videos played during a phone call of the owner’s, because the call state was not checked first.

### Hand-test list for the owner (2026-12-01 evening)

**Pixel** (what only a hand can test)
1. Play a video; swipe up and hold with a finger, then come back: it stays paused. Same after a swipe Home.
2. Play a song and unplug or disconnect headphones: it pauses.
3. Leave a song playing for 15 minutes with the screen off; swipe the app away: the music stops.

**Google TV (Lumio)**
1. Songs library with the remote: album, Play all, Previous and Next, repeat, Back to the same song; the remote’s play/pause key.
2. One of the MKV files that could not be sought: seek.
3. During a video press Home and return: paused. The Sound panel’s Auto line and hint don’t overlap.
4. A film with real surround sound still plays as before.
5. A film with subtitles: with the controls showing, the subtitle stays above the seek bar.

**Mac**
1. Add your real music folder as a Songs library: albums, artists, covers, Hindi names; play a song in the browser.
2. TMDB settings → Fix match → choose the right “Love”; its posters change in the apps. (Tests used a stand-in for TMDB.)
3. The app’s Settings screen shows its last button; the film-library hint appears for a folder of episodes.
4. The window itself was not opened in tonight’s tests. The self-update can only be tried with the release after 1.6.0.

**Windows** is Beta: CI only.

## Phase

**Phase 2** since 2026-12-01 (owner). Before it: **phase 1** (owner's authorization 2026-11-29: "yes, start Streamflix in two parts"; KS-Suite autonomous standard): server and security, no JaiPlayer change ([Phase 1 plan](plan-phase1-security.md), from the approved [architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j)). Phase 2 (client playback on JaiPlayer's tagged module, desktop client players) waits for that tag. DEV 1.5.0 (player on JaiPlayer's module) stays on `dev`.

## Releases

- **Production, 2026-11-30** (phase 1, ks-utility `v0.22.0`), each approved by the owner: `android-v1.5.1`, `google-tv-v1.5.1` and `mac-v1.5.1` from `3efbdfa` (“Approve 3efbdfa”, then “Split as 1.5.1”); `windows-v1.5.2` (Beta) from `dfdc71f` (“Approve dfdc71f”). Release pull requests [#1](https://github.com/kumasumit/ks-streamflix/pull/1) and [#2](https://github.com/kumasumit/ks-streamflix/pull/2); `main` is at `dfdc71f`.
- **Published nothing:** `v1.5.0` (cancelled: no Mac runner), `windows-v1.5.1` (the release check needs the app folder, which packaging the installer did not write; fixed in `dfdc71f`), `v1.4.0` (tag not on `main`). The tags stay.
- **Release runs to remember:** the Mac verification once got no runner (re-run passed); `PhotosFlowTest` timed out once on the Windows runner (re-run passed).
- **Before 1.5:** `v1.3.1` (all four builds, 2026-11-27).

## Owner's Mac test of `5aa6fde` (2026-11-29)

Found and fixed on `dev`: (1) **a library scan found nothing** (blocker): macOS had refused the DEV app the Downloads folder (system privacy log, 18:13) and the scanner silently skipped what it could not open; the same folder gives 40 episodes to a process that may read it. Now adding a folder the server may not open is refused with what to do, a scan and the dashboard name what could not be opened, nothing there is removed (before, items were removed if access was taken away), and the app declares why it asks for Desktop, Documents, Downloads and drives. (2) The device list is a table; Android devices pair under the name the owner gave them (from the next pairing). (3) "Add a library" has Browse and path suggestions, for the signed-in owner on the server computer. (4) The kind "Films" is "Movies". (5) Compared with Jellyfin 12.4.0 on the same folder: the 40 episodes in 4 series match the files. Series names stay as StreamFlix shows them, season included ("Ishqa Ishqa S01"), by the owner's choice (2026-11-29); Jellyfin shows "Ishqa Ishqa". Songs and Photos: proposed, not approved, not built.

**Known:** the DEV and production Mac apps are not signed with a stable identity, so macOS may ask for folder access again after each new install; an already refused folder is allowed in System Settings › Privacy & Security › Files and Folders. **Next action:** a new DEV build, the owner's retest and approval of an exact commit.

## Owner's test of `d2678a6` (2026-11-29)

Two requests, fixed on `dev`: the pairing screen has a **Device name** box, filled with the device's own name and remembered once changed (Up and Down on a remote leave the boxes); **Change server** keeps the server in use until another is paired or signed in, so Back returns instead of leaving the app. **Songs and Photos libraries** come after phase 1, Photos first (owner); benchmarking waits until StreamFlix is complete as the approved review describes (owner). **Next action:** the owner's retest on a new DEV build and approval of an exact commit.

## Test round on `0568abf` (2026-11-29)

TV (Lumio): posters, pause, ±10 s, audio switch, subtitles, speed and sound worked; found and fixed: Back did not close a player list, subtitle tracks of one file all had the same name (now language first), and adding a folder another library uses showed a raw database error and left an empty library (now refused). Added 2.5× (owner). Test server on the Mac (the `0568abf` app, own data): wrong PIN, three tries; pairing under a custom name; rename and move keep progress; a disk image unplugged and replugged is noticed (12 s, 20 s). CI keeps the built FFmpeg and Gradle's caches. **Next action:** the DEV build with these fixes, the owner's retest and approval of its exact commit. **Phase 2 list:** TMDB match for same-named series ("Love"); TMDB logo; hint for episodes in a Movies library; try ks-utility's faster DEV builds.

## Next build after the owner's device tests (2026-11-29)

Built on `dev`: series show as one card each with the episode count and open to seasons and episodes; the home screen is re-read when the app returns, and a row whose videos are only unavailable says so; cards are one size; the phone player has touch controls (play/pause, seek bar, ±10 s, audio, subtitles, speed to 3×, sound presets, fit/fill) in full screen; the TV player opens the same choices with Up; subtitles move above the controls; a revoked device stops playback and says it is no longer paired; the dashboard's folder warning stays inside its card; the new `frame-posters` plugin takes the picture two minutes in (else earlier) when a video has no poster; TMDB answers and images are kept at most six months and its notice is on the settings page.

**Checked:** `./gradlew check` and `ks-suite-check`; phone and Google TV emulators (series, controls, speed, subtitles, sound, fill, revocation while playing). **Device test of `9368dfb`:** on the TV, cards further down kept no poster (a load cancelled by scrolling was saved as "no picture"); fixed, asked once more after a failure. TMDB's first search result can be the wrong series ("Love"); open. Decided (owner): no built-in TMDB key. **Open:** TMDB's logo beside the notice; episodes in a Movies library show no hint to use a TV shows library. **Next action:** the DEV build, tests on the owner's Pixel and TV, the owner's retest and approval of an exact commit.

## Module tag (2026-11-29)

`ks-jaiplayer` is pinned to `playback-v1.0.0` (`1f2fb25`, owner: "Yes, move and rebuild"), 19 commits after `be62c80`; no app code changes beyond comments. `./gradlew check` and `ks-suite-check` pass. Phone emulator (debug build): PIN pairing, a transcoded AVI, a remuxed MKV, a direct-play MP4 with seeking, revocation back to pairing (video already buffered kept playing). The emulator has no Dolby decoder, so Dolby audio arrives converted, and it cannot decode the HEVC HDR sample; both behave the same on `be62c80`. Not checked: Dolby sound on a real device with this pin. **Next action:** the new DEV build, the owner's test and approval of an exact commit.

## DEV build, phase 1 before the pin move (2026-11-29)

[Run 46246806002](https://github.com/kumasumit/ks-streamflix/actions/runs/46246806002), commit `87adf53` (all builds succeeded). Later commits change only specs and the CI start-up checks, not the apps. **Next action:** the owner's manual test and approval of an exact commit; nothing is merged, tagged or released.

**Built:** TLS with a persistent server identity, setup and pages on this computer only, PIN pairing and device credentials, revocation that closes streams, device-bound stream links, external drives, encoder detection with a software fallback ([Phase 1 plan](plan-phase1-security.md)); Android 17's local network permission.

**Checked:** `./gradlew check` and `ks-suite-check` pass at `87adf53`; phone and TV emulators (pairing, direct and HLS playback, revocation). Pixel 11 (Android 17, this DEV build, Wi-Fi): permission asked, refusal explained and asked again, discovery, PIN pairing, an AC-3 film with sound, revocation returns to pairing. CI at `87adf53` failed on macOS and Windows because its start-up checks still asked the TLS port in plain HTTP; the checks now use the loopback port and also require TLS on the network port (the CI result is on pull request #1).

**Not checked:** the Lumio TV with phase 1, the macOS DEV window and tray, the Windows `.msi` by hand, your own drives and films.

**Known limitations:** no backup and restore (owner-accepted, [Phase 1 plan](plan-phase1-security.md#not-in-this-phase-from-the-review-still-open)); apps older than this release cannot connect and are not told why; no Windows firewall rule is added.

## DEV build 1.5.0 (2026-11-29)

[Run 46235959021](https://github.com/kumasumit/ks-streamflix/actions/runs/46235959021), commit `e060e8a` (all four builds succeeded; it replaces run 46231077081 at `05da348`): the player on JaiPlayer's playback module, pinned to its HLS commit `be62c80`; the detail screen keeps Play and Resume visible. The one later commit (`26b1923`) changes only the release version check. [CI](https://github.com/kumasumit/ks-streamflix/actions/runs/46236169407) passes on Linux, Windows and macOS at `26b1923`.

**APK size:** phone 3.17 MB, Google TV 3.17 MB, against 1.96 MB in v1.3.1 (+1.2 MB, the module's FFmpeg AC-3 / E-AC-3 decoder).

**Device check passed** (DEV beside production 1.3.1 on both; DEV server on the Mac; full check on `05da348`, recheck on `e060e8a`: the 53-track episode and a one-track film on the TV and the Pixel, the subtitle row scrolls with the remote and by swiping, Play / Resume stay labelled, playback and saved progress):
- Pixel 11: sign in, browse, play, seek, pause, resume from where it stopped, subtitles, audio track change (Hindi → English), the Dolby (AC-3) film plays with sound (the Pixel's Dolby decoder fails; the module's fallback keeps sound), a file needing transcoding (AVI, MS-MPEG4 → H.264 HLS), back to the library with progress saved.
- Lumio Google TV (remote keys): the same; resume carried over from the Pixel; AC-3 in 5.1.
- Production 1.3.1 opens beside DEV and does not see the DEV server.

**Found, not fixed (outside the player):**
- StreamFlix has no "next episode"; not built.
- TV sign-in: Down does not move from the name field to the password field.
- The Pixel could not reach the Mac's server over Wi-Fi (no discovery, no connection; the Mac's firewall is off, the TV reached it), so it was tested through `adb reverse`.

**Release protections** (after JaiPlayer 1.12.0 shipped a DEV version): a production build takes its version from the tag only, and a check after every release packaging task fails the build before publishing when a file reports `-dev` or another version ([DEV builds](dev-variant.md)). Proven locally with production 1.5.0.

**Tests:** `./gradlew check` and `ks-suite-check` pass; CI passes at `26b1923`.

**Not checked (the owner):** the Windows `.msi`, the macOS DEV window and tray, your own films and use.

## DEV build 1.4.1 (2026-11-28, replaced by 1.5.0)

[Run 46139536537](https://github.com/kumasumit/ks-streamflix/actions/runs/46139536537), commit `88cc38e` (all four builds succeeded; [CI](https://github.com/kumasumit/ks-streamflix/actions/runs/46139535334) passed on it). It replaces the first one (run 46134989162, `35b9ef5`): a DEV build's Settings now shows its version, and DEV no longer turns start at login on by itself.

**Passed** (macOS arm64 on the owner's Mac; phone APK on the `ks-phone-36` emulator):
- Identity: APKs `com.ks.streamflix.dev`, "KS StreamFlix DEV", signed `CN=KS-Suite DEV`; macOS `com.ks.streamflix.dev`, "KS StreamFlix DEV".
- Side by side: macOS DEV beside v1.3.1, both servers running (8752 and 8742), separate pages and cookies; Android DEV beside production 1.4.0.
- The macOS DEV app, started with `--background`, set no login item.
- DEV phone app: finds only the DEV server, refuses the production server, signs in, browses, plays a video; Settings shows `1.4.1-dev+88cc38e` in English and Hindi.

**CI:** passes at `cbc4e3b` (push and pull request); the commits since the DEV build change only a test and docs.

**Not checked (the owner):** the Pixel 11, the macOS DEV window and tray, Google TV, the Windows `.msi`.

## Adopted from ks-utility v0.19.0 (2026-11-28)

- The [DEV variant](dev-variant.md) on all four builds; `release.yml` passes the four `DEV_*` secrets.
- `ks-utility-bump.yml` calls the shared workflow; it runs on its own only once it is on `main` (next release).
- **Tests:** `./gradlew check` passes (78 tests on this Mac, where the Windows-only ones return early; budgets, since removed, within limits); `ks-suite-check` passes. The DEV and production Android manifests were checked.
- **Not yet checked:** DEV installers and APKs (first DEV build), side-by-side install on the emulators and the Mac, and on a real phone, TV and Windows PC (the owner).

## Tests on `0568abf` without playback (2026-11-29, owner: "do all remaining tests")

Passed on the owner's Mac, Pixel and Lumio TV: dashboard from the menu bar without a password; Scan; Downloads access off (both libraries named, nothing removed) and on again (a Scan of each library brings the videos back); both devices revoked and paired again under their names, the TV with remote keys. Found and fixed: a device revoked while the app was closed got no explanation, and a phone held sideways could not scroll to Change server. Owner's request: wider, shorter, rounder cards in the apps (square picture, so tall posters are cropped) and on the dashboard. **Open:** the two Windows checks (no Windows PC) and playback (Dolby, HDR, a converted file).

## Test files on the devices

Owner's rule (relayed 2026-11-29): delete none while JaiPlayer or StreamFlix development is going on; afterwards delete only what is listed here, and leave anything unsure.

| Device | Path | Added |
|---|---|---|
| Mac | session scratch folder `…/6d4008fb-d311-42c8-ab6f-1e3410fe7051/scratchpad/`: `tm/` (4 test videos, 2 subtitle files), `tdata/` (test server data), `drive.dmg` | 2026-11-29 |
| Mac | `~/Downloads/ks-test-films/` (Sintel Dolby samples, HDR10 samples): used by StreamFlix tests; who added it is to be confirmed, so leave it | 2026-11-28 |
| Mac | the same scratch folder: `tm/album/`, `tm/photos/`, `tm/hdr/` (copies of two `ks-test-films` samples), `tm/nx/` and `tm/chap.txt`, `ph/`, `heic/`, `pdrive.dmg`, `rel/`, `tdata2/`–`tdata4/`, `dl-e361011/` | 2026-11-29/30 |
| Emulators (`ks-tv-36`, `ks-phone-36`) | DEV test builds and `/sdcard/ui.xml` | 2026-11-30 |
| Pixel 11 | `/sdcard/ui.xml` (screen dump of the test script) | 2026-11-29 |
| Lumio TV | `/sdcard/ui.xml` (screen dump of the test script) | 2026-11-29 |

## Owner's requests during testing (2026-11-29)

The server can be renamed on the dashboard (kept in the data folder; empty goes back to the computer's name; apps show it the next time they open).

## Playback on the new engine (`9718d35`, 2026-11-29)

Passed on the Lumio TV and Pixel 11: resume across devices (TV 11:22 resumed on the Pixel), pause, ±10 s, audio switch, subtitles, 2.5× speed; no crash in the logs. Not tested: a file the server converts, Dolby and HDR (none in the owner's libraries). Fixed from the owner's remarks: the focus ring hugs the buttons on TV; tracks are named by language, equal ones numbered; Down no longer leaves a player list. TV layouts checked on the emulator at 720p and 1080p (two densities); physical sizes (43–75 in) share these layouts; a 4K interface could not be emulated.

## Playback engine and Apple silicon (2026-11-29)

- The player engine moved to ks-utility's `playback-engine` (owner: "Yes, switch first"), pinned at `0a3adb7` (untagged, DEV only); `ks-jaiplayer` removed; no behaviour change. The release workflow is called at `@dev` with the FFmpeg caches: **before a production release** ks-utility is tagged, the pin moves to the tag and the caller back to `@main` without the cache inputs.
- The macOS app is Apple silicon only: about 30 MB (uncompressed) of Intel libraries removed (`skiko` 22.2 MB, netty QUIC 6.8 MB, `sqlite-jdbc` 1.3 MB); the build fails on any Intel code before the `.dmg` is made.
- Playback tests on a build with the old player (audio switch, subtitles, resume) are repeated on the new one. **Windows (owner, 2026-11-29):** releases as a **beta**, accepted on CI evidence, not passed: the two Windows checks (install the `.msi` with the firewall step; set up, pair and play) rest on [CI run 46286012169](https://github.com/kumasumit/ks-streamflix/actions/runs/46286012169) (Windows job: installs, starts, uninstalls the `.msi`; tests pass). Release notes must say **Windows: Beta** and name the limits ([Constraints](constraints.md)); the shared release workflow adds the label and the limits (`known-limits` in `release.yml`) from ks-utility `0c8913e` (on its `dev`); while the caller is at `@main` without it, add them to the draft's notes by hand. The owner still approves the exact commit and platforms (Mac, Android, Google TV, Windows beta).

## Phase 2 authorization (owner, 2026-11-29)

"after Photos is tested, approved and released in phase 1. Work on all remaining work based on architecture review in phase 2. Don't stop until all features and specs as described in architecture review are built." Plan approved the same day: [Phase 2](plan-phase2.md), five release trains (2A to 2E). Starts only after phase 1, with Photos, is released. It covers every item still open in the [architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j) (client playback and desktop client players, the packaging split, desktop client Photos, backup and restore, and the items [phase 1](plan-phase1-security.md) lists as not in it), then Songs per [its plan](plan-songs-photos.md). Production releases still need the owner's approval of the exact commit and platforms.

## Owner’s instruction (2026-11-30)

"finish the photos test and fix any bugs, dont release start phase 2 on ev" and "dev": finish testing Photos and fix its bugs, release nothing, then start phase 2 on `dev` (train 2A, behind build flags that are off in the tested build). It replaces the earlier condition that phase 2 waits for the phase 1 release.

## Phase 2 started (2026-11-30)

Owner, once the Photos DEV build [46295761840](https://github.com/kumasumit/ks-streamflix/actions/runs/46295761840) (`e361011`) was done: "after photos build is done, start phase 2 dont wait for any testing" and "use streamflix architecture review artifact and build phase 2, also build things skipped in phase 1 after photos is built". The build passed and is installed on the Mac, Pixel and TV; nothing is released. Phase 2 lands on `dev` behind build flags (`streamflix.trains` in `gradle.properties`, empty; `-Pstreamflix.trains=A` switches train A on).

**Skipped in phase 1, and where each is built:**

| Item | Built in |
|---|---|
| QR pairing; server key and device credential in Keychain / DPAPI; viewing profiles; several servers; administration from the home network | [train 2B](plan-phase2.md) |
| Backup and restore | train 2C |
| Remote access (native and browser) | train 2D |
| Browser playback from another device on the home network | in no train: the pages answer only on the server computer. **Question for the orchestrator** |
| Photos: location and “Download original” in the apps; photo date and size when opened from the home screen | not yet built |
| TMDB logo | not yet built; same-named series match and the Movies-library hint are on `dev` (2026-12-01) |
| TV: Back returns to the row and button left, “See all” and far rows included | fixed 2026-11-30, checked on the TV emulator |

**Train 2A so far (flag A):** the phone and TV player gets the paired server’s key and checks it on every request (sign-in header in place of a stream link, subtitles included); the device profile comes from the engine’s `capabilities()`; a format the device cannot play is asked for once more, converted (`PlaybackRequest.convert`); untrusted, refused and unreachable servers have their own messages. Checked with the flag off and on (module tests, desktop client tests) and on the TV emulator with the flag on: an AC-3 film direct with both audio tracks, an HEVC HDR file converted after the emulator’s decoder failed. Open in 2A: the message for older apps, and the open items of the entries below.

**Skip intro and Next episode (flag A, 2026-11-30; [plan](plan-skip-intro-next.md)):** *built* - the `playback-marks` server plugin (chapter names in English and Hindi; our own fingerprint comparing a season’s first 10 and last 8 minutes; the owner’s marks per episode or season on the dashboard; its own database, schema 1; works only while nobody is streaming) and client plugin; in the phone and TV player the Skip intro and Skip recap buttons, the Next episode card (10 s countdown, 20 s before the end without credits), Watch credits, “Are you still watching?”, and the two settings. The bundled FFmpeg gains the `pcm_s16le` encoder and muxer. *Decisions* (to confirm): the settings are kept on the device (profiles come in 2B); an intro skipped on one episode is skipped on the following ones as each reaches it (a cold open still plays); “three episodes with no input” asks at the start of the fourth; the episode left at its credits counts as watched. *Browser pages* (2026-11-30): Skip intro, Skip recap, the Next episode card and “Are you still watching?” under the video, S and N keys; checked in a real browser (Skip, countdown, next episode with its intro skipped). Not in the browser: the two settings (auto-play is on), and the buttons while the video itself is full screen. *Checked*: `./gradlew check` with the flag off; with it on, client and plugin tests and both debug APKs; on generated audio, ten episodes’ intros and credits within 2 s in at least nine. *Not checked*: any device or emulator (remote focus included), real series (accuracy, and the time a full season takes), Skip landing within 1 s on devices.

**Media session, Picture-in-Picture and Watch Next (flag A, 2026-11-30):** *built* - an Android media session for the built-in player (play, pause, seek, Next episode), with a media notification on the phone; Picture-in-Picture on the phone (entered on leaving while playing; closing the window pauses; ends when playback ends); on Google TV one Watch Next entry per film or series, saved while playing, removed when watched (the server’s watched share) or on signing out, revocation or a change of server, replaced when the next episode starts; selecting it opens the item’s page. The TV’s Watch Next permission and the phone’s Picture-in-Picture attribute are merged only with the flag on (`src/trainA` manifests). *Decisions* (to confirm): Android’s own media session, notification and TV provider APIs, so no new library; the entry’s picture is the app’s banner (a server poster would carry its address) and holds only titles, numbers, position and the item id; lint’s `NotificationPermission` is switched off (media session notifications need no permission). *Limits*: no foreground service, so a hidden app may be stopped by Android, and Next pressed while the app is hidden starts the episode when it is shown again; an item marked watched elsewhere stays in the row until played. *Checked*: `./gradlew check` with the flag off; with it on, both debug APKs, their lint and the desktop client tests (row and opening an item); merged manifests with both. *Not checked*: any real device (see the emulator checks under Night checks); the notification’s buttons and the remote’s media keys.

**Server / Client split and desktop client (flag A, 2026-11-30; [spec](desktop-client.md)):** *built* - the desktop app named KS StreamFlix Server (identity and data unchanged, no playback library); the KS StreamFlix client for macOS and Windows (PIN pairing, the key pinned on every API request, the engine's pinned transport, shared screens, a keyboard and mouse player, its own icon, libVLC bundled); each app's updater takes its own file. *Checked on the Mac*: `./gradlew check` with the flag off and on; both `.dmg`s packaged; the client's tests with real playback (no window, no sound), also with the packaged libVLC. *Not checked*: the client's window on screen, Windows, any installed copy. *Decisions* (to confirm): the client's folder and settings names and Windows install folder; credential in an owner-only file until 2B; N works whenever there is a next episode; closing the window quits (after saving the position).

**Blocked: the shared release workflow publishes one desktop app per system.** `release.yml` is unchanged. ks-utility needs: inputs for a second macOS and Windows module with a file-name infix (the server's `-server`); both built, version-checked (each app image on Windows) and collected as `<app>-v<version>[-server]-macos-arm64.dmg` / `-windows-x64.msi` (DEV names alike); both in "Exactly the expected files", `SHA256SUMS` and the notes; `release-verify.mjs` telling the two apart (today one kind and platform is one product, so identity, previous release, updater and start checks would mix them), the updater check using each app's own file rule, a first release of the client allowed, and each installed and started. The server must also be the larger file, or ship its new updater first ([Desktop client](desktop-client.md), Updates). Then `release.yml` gets the new inputs and `ci.yml` the server's new app and folder name.

**For ks-utility (engine):** `VlcPlayerEngine.stop()` can crash a host that draws the frames (worked around in the client); HDR information of a stream is not read.

**Flags-on CI (orchestrator, 2026-11-30):** `.github/workflows/ci-phase2.yml` builds and tests with `-Pstreamflix.trains=A` on Linux, macOS and Windows, the desktop client’s playback included on macOS and Windows (a skipped playback test fails there); no release files; skipped for document-only changes; a newer push cancels the older run. `ci.yml` (flags off) is unchanged.

**2A, “Update to keep watching” (orchestrator, 2026-11-30; [plan](plan-phase2.md)):** no plain-HTTP answer on the network. Apps installed before the trust layer learn of the update only from their own updater (GitHub releases); with flag A, new apps compare the server’s API version (sent over TLS) with theirs and say whether to update the app or the server, also when a paired server was updated since (tested both ways). **Before the first production release with pairing:** its release notes must say that older apps need this update to connect to the new server.

**2A, what is left:** the desktop client’s window on a real screen, which needs the owner’s approval for screen control or the owner’s own look (its player screen was checked drawn off screen in both languages); releasing the client waits for ks-utility; the open items in the entries above.

**Viewing profiles (flag B, 2026-11-30; [spec](viewing-profiles.md)):** *built* - users as profiles with the same IDs, per-device allowed profiles, short-lived profile sessions checked on every request (streams, links and conversions included), PINs with lockout, the dashboard page, and the picker in the phone, TV and desktop client apps. *Checked* on the Mac: `./gradlew check` with flags off and with A,B (migration both ways and security tests), both debug APKs with A,B, `ks-suite-check` rehearsal. *Not checked*: any device, emulator or window (D-pad focus on the picker included), the dashboard page in a browser, Windows. *Not done*: `ci-phase2.yml` still builds with A only. *Open (orchestrator)*: see the spec’s limits; browser sign-in on the server computer ignores profile PINs; whether removing a device’s paired profile should keep the device; a removed user’s watch history stays in `watch-state.db`, and a new user given the same ID sees it (also without the flag). QR pairing follows below; the rest of 2B is not started.

**QR pairing (flag B, 2026-11-30; [spec](qr-pairing.md)):** *built* - the `qr-pairing` server plugin with its dashboard page and own QR encoder, the protocol on one pinned TLS connection, the link confirmation screen and paste field in the phone and desktop client apps, and the phone app’s `ksstreamflix-pair:` link filter (`ksstreamflix-dev-pair:` in DEV). TVs keep the PIN. *Checked* on the Mac: `./gradlew check` with flags off and with A,B, both debug APKs with A,B, `ks-suite-check` rehearsal; security tests (spent, expired, wrong secret, wrong key with nothing sent, replay on another connection, attempt limits, logs); QR codes against CoreImage and Vision. *Not checked*: any device or emulator, a real camera scan, the dashboard page and the new screens on screen, Windows. *For the owner*: scanning inside the app needs new libraries, none added - CameraX and ZXing core (both Apache-2.0, about 1 to 2 MB added to the phone APK, estimated), or Google’s code scanner (Google’s terms, needs Play services, under 1 MB, estimated); ML Kit’s bundled scanner (Google’s terms, several MB) sends usage data, against the no-analytics rule.

**Device names and permissions (flag B, 2026-11-30; [spec](device-permissions.md)):** *built* - rename (there was none for devices), per-device libraries and "remote access allowed" on the profiles page beside the allowed profiles; the library limit enforced by the core's access check; the name in the apps' Settings. *Checked* on the Mac: `./gradlew check` with flags off and with A,B (security tests: lists, items, pictures, streams, old links and conversions, plugin routes; open stream closed), `ks-suite-check` rehearsal. *Not checked*: any device, emulator or window, the dashboard page in a browser, Windows. *Not done*: "remote allowed" is enforced by nothing until train 2D's listener. *Open (orchestrator)*: without flag B the browser pages' add, scan and remove library actions accept the owner's paired device over the home network; the TMDB settings page accepts it with the flag on or off.

**Several servers (flag B, 2026-11-30; [spec](several-servers.md)):** *built* - in the phone, TV and desktop client apps: saved servers with their own pinned key, credential, addresses, profile and focus; the Servers screen (switch, add, remove); per-server Watch Next entries; the single saved server migrated, and kept in the old settings for a build without the flag. *Checked* on the Mac: `./gradlew check` with flags off and with A,B (two real servers: switching, isolation, revocation of one, flag off and on; PIN pairing and real pinned connections in the desktop client's tests), both debug APKs with A,B, `ks-suite-check` rehearsal. *Not checked*: any device, emulator or window (D-pad focus on the new screens and the Watch Next row’s rewrite included), Windows. *Left of 2B*: Keychain / DPAPI / Keystore storage for the keys, administration from the home network.

**Secure storage (flag B, 2026-11-30; [spec](secure-storage.md)):** *built* - the server’s key password, stream-link secret and TMDB key, the server window’s credential and the desktop client’s credentials are also kept in the macOS Keychain or Windows DPAPI (system tools, no new dependency); the phone and TV seal a credential still saved plain. Plain copies stay, so a build without the flag keeps identity and pairings; a `remove-plain-keys` file removes them after a read-back, and deleting it brings them back. *Checked* on the Mac: `./gradlew check` with flags off and with A,B (fake store; one round trip in the real Keychain under a test-only name, removed), both debug APKs with A,B, `ks-suite-check` rehearsal. *Not checked*: DPAPI (first run is the flags-on and normal CI on Windows), any installed app, locked-Keychain dialog, any Android device. *Open (orchestrator)*: “no key or credential is in a plain file” holds only after the explicit step; when it becomes the default.

**Administration from the home network (flag B, 2026-11-30; [spec](network-admin.md)):** *built* - off by default; set up and turned on only on the server computer with its own passphrase; `/home-admin` on the TLS port for home addresses: scan, remove a device, rename the server; lockouts, short sessions, Host, Origin and CSRF checks. No new dependency. *Checked* on the Mac: `./gradlew check` with flags off and with A,B, `ks-suite-check` rehearsal. *Not checked*: any browser, a second device, the installed app, Windows (flags-on CI after the push). *To confirm (orchestrator)*: the allowed actions; Tailscale and public IPv6 addresses are refused. *Train 2B*: every item is now built; its owner test is open.

**Backup, restore and moving a server (flag C, 2026-11-30; [spec](backup-restore.md)):** *built* - the first two items of train 2C: the `backup` plugin (daily, manual, before-update and before-restore backups with `VACUUM INTO`, 7 daily and 4 weekly), `.ksbackup` without keys or credential hashes, restore from the dashboard (checked, confirmed, applied at the next start, undone unless the server starts cleanly), the passphrase-encrypted export that moves the server with a new instance number, and clients refusing an older or second copy. JDK only, no new dependency. `ci-phase2.yml` now builds A,B,C. *Checked* on the Mac: `./gradlew check` with flags off and with A,B,C, both debug APKs with A,B,C, `ks-suite-check` rehearsal; tests with fake stores (wipe and restore, move, wrong passphrase, damaged files, interrupted restore, two running copies). *Not checked*: the dashboard page in a browser, any device or window, a second computer, Windows (flags-on CI after the push), the real Keychain or DPAPI, large libraries. *To confirm (orchestrator)*: the spec’s limits. *Left of 2C* then: the next entry.

**Locate Drive, drive validation and network shares (flag C, 2026-11-30; [spec](drives.md)):** *built* - Locate Drive on the dashboard (every item matched by place, size and first and last megabyte, or by contents under a new name; otherwise refused; nothing removed); items of Windows folders are kept on macOS (before, a scan removed them); suggestions from connected drives; network-share notes; disk image tests; the owner's real-drive checklist. No new dependency. *Checked* on the Mac: `./gradlew check` with flags off and with A,B,C, `ks-suite-check` rehearsal. *Not checked*: the pages in a browser, real drives, Windows (flags-on CI after the push), real network shares, a second computer. *Not built*: the Windows firewall rule (needs a replacement WiX source, a licence decision and a Windows machine; see the spec). *To confirm (orchestrator)*: all-or-nothing matching; how to build the firewall rule.

**Fixed (2026-11-30, found while building profiles):** a removed user’s watch history stayed, and the next user added could get the same ID and see it. It is now deleted with the user, and left-over history is removed at the next start. **The tested build `e361011` still has this** (it needs a user to be removed and another added).

**Remote access, server side (flag D, needs B, 2026-11-30; [spec](remote-listener.md)):** *built* - train 2D part 1: the separate remote listener (own port, off by default, API only for paired devices allowed remotely), dashboard page, "Stop remote access" on the dashboard and in the menu bar / tray, connection and request limits, trusted-proxy list, lockouts for sign-in and pairing, redacted output, and a monthly dependency and FFmpeg CVE workflow. No new dependency; no UPnP. *Checked* on the Mac, loopback only: tests with flags off and A,B,C,D. *Not checked*: another network, a router or real proxy, the page in a browser, the menu bar and tray items, Windows (flags-on CI after the push), the CVE workflow’s run and its calls to OSV and NVD. *Not built*: the rest of 2D (apps, endpoints, wizard, browser remote, VPN guide), IPv6. *To confirm (orchestrator)*: the limits; info needing a credential remotely; photo originals remotely where allowed.

**Home and away (flag D, needs B, 2026-11-30; [spec](endpoints.md), [VPN guide](vpn-guide.md)):** *built* - train 2D part 2: signed address lists, the apps finding the server at home or away over the pinned connection (backoff, 5-minute stop, "Try again", playback following), the dashboard's steps with router guidance, CGNAT and IPv6 checks and "Verified" only after an allowed device came in from the internet, IPv6 on the remote port, the VPN guide. No new dependency, no outside request. Also fixed two tests that failed in CI on `7d99739` (a remote stream draining before the permission check on Windows; a disk image staying mounted on macOS). *Checked* on the Mac, loopback only. *Not checked*: see the spec. *Not built*: browser remote (acme4j). *To confirm (orchestrator)*: the spec's decisions and limits.

**Browser remote access (flag D, needs B, 2026-11-30; [spec](browser-remote.md)):** *built* - train 2D, S6: a plugin that exists only with flag D (acme4j 5.1.0, server apps only), its own listener, Let’s Encrypt by HTTP-01 (short-lived profile for an IP address) after the terms are accepted on the dashboard, unattended renewal without restart, administrator-issued sign-ins with lockouts, secure cookies, Origin and CSRF checks, browsing and playing only; “Stop remote access” stops it too. *Checked* on the Mac, loopback only, with a fake ACME server in the tests; a week of renewal simulated. *Not checked*: a real authority, domain or IP certificate, forwarded ports, a real browser, a real week, Windows, a packaged app. *Open question*: which DNS or dynamic DNS providers, if any (DNS-01, name updates). *To confirm (orchestrator)*: ports 8745 and 8746, the sign-in limits and session lifetimes, no watch progress in these pages.

## Decisions B1 to B4, B6 and B7 (2026-11-30)

Built on `dev`, not committed when written ([Phase 2](plan-phase2.md#decisions-during-the-build-orchestrator-2026-11-30)):

- **B1** (in every build, for the next DEV candidate): a conversion's playlist and segments need the device's credential or a key for that device and conversion; the session ID alone is refused on every listener. It was a gap in the phase 1 claim.
- **B2** (flag B): keys are moved to the secure store and the plain files removed; the `remove-plain-keys` file is gone; a failed move keeps the file and the dashboard says so ([secure storage](secure-storage.md)).
- **B3** (flag C): the restore preview says "Devices will need to pair again" and points to the encrypted export.
- **B4** (flag D): the name is checked against the server's internet address before a certificate is asked for; no provider APIs ([browser remote](browser-remote.md)).
- **B6:** QR pairing needs the new `streamflix.flags=QR`, empty; the flags-on CI sets it. Phase 2 pairs by PIN.
- **B7** (flag C): the [Windows firewall rule](windows-firewall.md), asked on first start and offered on the dashboard.

*Checked* on the Mac: `./gradlew check` with flags off and with A,B,C,D, `ks-suite-check` rehearsal. *Not checked*: any device, emulator, window or browser (the new playlist addresses in the phone, TV and desktop players included), Windows, a real Keychain move, a real certificate or name lookup, `netsh`. *To confirm (orchestrator)*: B4 passes any internet address when none is known here; B7 rules are by port; nothing brings plain key files back after B2.

**Item page (owner, 2026-11-30):** the apps' page of an episode has Play (or Resume), Previous episode and Next episode (the page changes in place; dimmed where there is none), and a Watched box on films and episodes, ticked when watched and settable either way. Not in the browser pages. Not behind a flag: it is in the next DEV candidate.

## Night checks (2026-11-30)

- **Installed `e361011` build, own test data on the Mac:** photo formats (HEIC included) shown upright without location, originals refused; 10,000 photos scanned in 6.5 s while a video served; drive unplug 12 s, replug 14 s; direct, remux and conversion of an HDR and a Dolby film; a photo-library video served without its location.
- **Phone emulator, same build:** pairing, timeline, folders, albums (empty), viewer with swipe, details and slideshow, photo-library video and a Dolby film played, Resume saved. The HDR film does not play there (flag A converts it).
- **Fixed on `dev`:** a paired app that could not reach the server at start showed the pairing screen; it now stays signed in with “Try again”. On devices whose own decoders lack AC-3, the tested build has the film converted with one audio track; flag A plays it directly.
- **Train 2A, TV emulator, flag A:** Skip intro (from a chapter), Next episode card and the next episode starting after its intro (`04cbf49`).
- **Media session, Picture-in-Picture, Watch Next, flag A, emulators:** on the TV emulator the session is active, an episode appears in “Play Next” with progress, opens its page, and goes when finished (fixed: the picture was blank until the banner became a bitmap named by number); on the phone emulator the film keeps playing in Picture-in-Picture and returns, with its notification.
- **Not tested:** the Pixel 11 (locked overnight) and the real Lumio TV (switched off): pending until the owner says so.

## Pending

- **Photos, in phase 1** (owner, 2026-11-29: "Full Photos in phase 1"; [plan](plan-songs-photos.md)): *built* - the Photos kind, the `photos` plugin (JPEG, PNG, GIF, BMP, HEIC, WebP; JPEG turned upright), a flat grid and full-screen viewer (TV and phone), a grid in the browser, original files never sent; on the server also the photo and album database, date taken, folder and server albums, a paged timeline and month index (API only, owner changes albums on this computer). *Built* also in the phone and TV apps (untested on devices): timeline with month chips, paging, folder and album browsing, zoom, details, slideshow, pinch to change columns. *Built* on the server and dashboard: album editing (this computer), one folder album per library folder, the browser timeline, the location setting (off by default), per-device “Download original” (off by default; refused for a file with a location while the setting is off), 1 GiB picture caches made at low priority and slowed while someone streams, RAW embedded previews. *Built* too: phone videos in photo folders (played with their location and other data blanked), and the download rule when location is off (JPEG sent with it removed, other formats refused with a message). Untested on devices and with real phone files. *Open* - the apps showing location and download, phone videos in photo folders, zoom, slideshow, pinch grid, details, thumbnail cache limits, the location setting, RAW previews, WebP output, "Download original", the acceptance criteria.
- Songs ([plan](plan-songs-photos.md)): after phase 2.
- Windows: the owner's hands-on test on a real Windows machine. Windows stays beta until it passes.
- [KS JaiPlayer as the default player](plan-jaiplayer-default.md): on hold; replaced by the [playback engine](playback-engine.md) on JaiPlayer's module.
- Before a production release: JaiPlayer tags the module (`playback-v1.0.0`) and StreamFlix moves its pin to that tag; JaiPlayer's `be62c80` adds HLS to the module itself.
- [Per-platform optimization plan](plan-per-platform.md): steps 1–4 built (step 4 unreleased), step 5 onwards open.

## Decisions and blockers

- Found on the owner’s TV (2026-11-30, `e66fa23`): resuming under 30 s in started from the beginning (**fixed**: the player opens exactly where chosen); the player’s lists showed the file’s track labels (**fixed** in StreamFlix: language alone, numbered). The next episode keeps the chosen audio and subtitle (**fixed**). Open, shared screen: “Watch credits” cannot be reached with the remote (focus returns to “Play now”; Back does the same job).
- Decided (owner, 2026-11-30): the sound is **Original by default**; “Check for updates automatically” is a switch. The server is renamed in the Mac and Windows window (and on the dashboard); phones and TVs show it, they cannot change it.
- Decided (owner, 2026-11-30, on the TV): subtitles are listed as the language only, numbered when there are several (“Hindi 1”, “Hindi 2”); the audio list follows mockup A (spaced side panel, language names). The item page does this since this change; the player’s lists are ks-utility’s.
- **Shared player screen in use** (owner, 2026-11-30: DEV build on it first; phase 1 includes it): the phone and TV player is ks-utility’s `playback-ui` with its Sound panel (pin `a758bdc`; StreamFlix’s own sound options removed); StreamFlix’s own screen and the `TV_CONTROLS` flag are gone. Replaces candidate `8d78b77`. Seen on emulators with `0c725d3`, for ks-utility: subtitles are drawn under the controls; after a pause by the remote’s media key nothing has the focus. The Mac server app has no player. After the owner’s pass: ks-utility tags v0.22.0 at the pinned commit, StreamFlix moves to the tag and `@main`, then releases.
- Phase 1 candidate (2026-11-30): `8d78b77`, DEV build run 46370110226, installed with the owner’s OK on the TV, Pixel and Mac (replaces `967b379`); the owner’s test is open. The release follows their approval and the ks-utility v0.22.0 tag.
- Dropped (owner, 2026-11-30): no Samsung or LG versions; no `tv/samsung-tizen` or `tv/lg-webos` folders.
- Decided (owner, 2026-11-30, KS-Suite `plan-playback-ui.md`): one shared player screen, `playback-ui` in ks-utility, which StreamFlix moves to after phase 1. Until then the TV player’s own buttons, clock and “Ends at” are **switched off** (build flag `TV_CONTROLS` in `streamflix.flags`); StreamFlix keeps supplying marks and the episode list.
- Removed (owner, 2026-11-30): “Open in KS JaiPlayer” and the `jaiplayer` client plugin; nothing is handed to another app (as decided on 2026-11-29). To follow: `CLAUDE.md` still names it, and KS-Suite’s `cross-repo.md` still lists the hand-off. The owner also wants one playback screen for StreamFlix and JaiPlayer; today the screen is StreamFlix’s own, only the engine is shared.
- Built (owner, 2026-11-30, after ks-download-manager v0.5.0), in no test build yet: the TV player has Previous and Next episode, play/pause and 10 s buttons, a clock and “Ends at”; the home screen has Search (client plugin `search`, over every library by name). **No Search or Home button in the player** (owner: the player is to serve JaiPlayer too). The speed list opens with the chosen speed and the two above it in view. StreamFlix’s own design; Jellyfin is only a reference.
- Decided (owner, 2026-11-30): the playback speeds are 0.25, 0.5, then 1 to 4 in steps of 0.25 (no 0.75); `watchingSpeeds` in `shared/client`.
- Decided (owner, 2026-11-29): the phone and TV player runs on JaiPlayer's playback module; no hand-off to the JaiPlayer app; desktop unchanged.
- The four `DEV_*` secrets are set (2026-11-28).

## Tests on `623fd40` (2026-11-30)

- Real TV, Pixel 11 and Mac. **Passed:** TV play controls, lists, Next and Previous episode, resume and saved place; Pixel leaving and returning; Hindi.
- **Failed:** TV Sound panel by remote (focus stuck on “Auto”, Reset not reached); “Watch credits” not reachable by remote; on the Pixel, Back with a player list open can leave the player (seen with the Back key; a finger gesture not confirmed).
- **Not done:** no HDR file for the HDR check; saving a server name on the Mac (a system dialog on the app); “Are you still watching?”.
- **Fixes for one next build, none built.** StreamFlix: subtitles listed twice and “Hindi (1)” in the player; a clear message while macOS’s folder question is open after an update; Previous and Next dimmed on the episode page after the player moved; the [episode page](episode-page.md). ks-utility (`playback-ui`): audio and subtitle list layout (mockup A), “Watch credits” and Sound panel focus, focus after the play/pause key, Back with a list open, subtitles under the controls, the “2×” badge behind the buttons, the Sound panel’s hint in portrait.
- Decided (owner, 2026-11-30, “Pause at once”): leaving the app pauses and saves the place; it plays on at the return; Picture-in-Picture keeps playing; no background audio for video. **Built** (`AwayPause`, with tests); device check below.

## Episode page and pause (2026-11-30)

- **Pause on leaving**, first build `b2d90ee` (DEV run 46402492148) on the Pixel: Home paused and the return played on; in the app switcher it kept playing, fixed since (pauses on the activity’s pause). Recheck on the next build; the Pixel was in use by someone else, so testing stopped.
- Seen on the Pixel with that DEV build: Android warns that `libandroidx.graphics.path.so` and `libffmpegJNI.so` are not 16 KB aligned (a debuggable build).
- **Episode page** built on ks-utility `a5c9998` ([spec](episode-page.md)); the player passes the app’s language and English first to the subtitle list. Not tried on a device.

## Tests on `e69104c` (2026-11-30)

- DEV run 46404223932 on the real TV, Pixel 11 and Mac. **Passed:** the new episode page and lists on the TV, the choice remembered, resume and Back, the next-episode card with “Watch credits” by remote, Home pausing and playing on.
- **Open for the next build (nothing built):** app switcher keeps playing; chosen audio not used by the player; film and episode page cut off at the right and not scrolling (code written, uncommitted); subtitles listed twice in the player; Previous and Next dimmed after the player moved episodes; focus and layout points in ks-utility’s screen (lists, equalizer, play/pause key, Back on the phone, portrait player).
- **With the owner:** saving a server name in the Mac window; “Are you still watching?”; Dolby, HDR and conversion files; whether the Mac window gets Search.
- Owner (2026-11-30): no new build until testing on all three platforms is complete.

## Fixes after the `e69104c` round (2026-11-30, owner: “Yes, fix and build”)

- ks-utility `db817e2` (Back answered by the shared screen). StreamFlix: the chosen audio is kept when a subtitle loads; the app switcher pauses; subtitles listed once; the episode page keeps Previous and Next after the player moved; buttons wrap and the page scrolls; a media file the computer holds back (macOS’s folder question) is reported with what to do. Tests added; device retest on the new build.

- **Moved to ks-utility `1b91319`** (2026-11-30): its player screen’s fixes for the findings of the `e69104c` round; the DEV build on it replaces run 46411599885.

- **Release candidate ks-utility `0b0e1f71`** (2026-11-30). On `baef2a6` (`1b91319`) the TV retest passed for the chosen audio, subtitles listed once, the list and focus fixes, the equalizer’s Reset, Previous and Next, Home and subtitle position; the Pixel was locked. Added for later: “Watched” wrapping on the TV and Mac page; video quality on item pages (owner).

## Full round on `f5182a2` and the next fixes (2026-11-30)

- **Passed** on `f5182a2` (ks-utility `0b0e1f71`), TV, Pixel and Mac: episode page, Back on lists, chosen audio and subtitles listed once, Next, Previous, resume, the next-episode card and “Watch credits”, focus after moving onto the last episode, Home, Search, Hindi, the Mac window and its settings in Hindi.
- **Found, fixed for the next build:** the app switcher kept playing (window focus); “Watched” wrapped on TV and Mac; the settings page did not scroll and named the version twice; a subtitle behind the centre buttons on an upright phone (ks-utility `aad7ac5`). Added: video quality labels (owner).
- **Owner:** saving a server name in the Mac window; Search on the Mac window or not; “Are you still watching?”; Dolby, HDR and conversion files.

- **Retest of `9e4a10a`** (ks-utility `aad7ac5`, DEV run [46421650466](https://github.com/kumasumit/ks-streamflix/actions/runs/46421650466), 2026-11-30): passed on TV, Pixel and Mac: the app switcher and Home pause and play on at the return, upright subtitles clear the buttons, quality labels (720p; 4K, HDR and Atmos by automated tests only), “Watched” on one line, settings on phone and TV. The notification shade pauses while open and resumes (owner: “Keep pause, auto-resume”). For later: the 2× badge over a long title (ks-utility); the Mac window cuts off the last settings button.
- **Candidate ks-utility `d3c1eb1`:** workflow-only on top of `aad7ac5` (faster DEV builds; no AAB unless `build-aab`), so the device results above stand.
- **Next:** the owner’s test of `9e4a10a` and approval.

## Owner’s hand test of `9e4a10a` (2026-11-30, in progress)

- **Fixed on `dev`, not yet in a DEV build:** the series “Love” took another series’ pictures (first TMDB result): chosen by the audio language now ([Plan](media-server-plan.md)); automated tests against a stand-in only, the real TMDB not tried.
- **Sent to ks-utility (`playback-ui`):** the TV list’s focus frame overlaps the next row; dragging the phone’s seek bar jumps back (the root’s swipe gesture seeks too; cause from the code).
- **Owner, next:** “now collect all the fixes and do it properly”. Also sent to ks-utility: playback pauses while a player panel is open and resumes on a tap outside or Back (the owner’s “shade”); the controls’ dimming leaves a strip at a phone’s cut-out; the 2× badge over a long title. Here: the Mac window’s Rename button has an outline.
- **Asked by the owner for the next build, not started:** a Songs library ([plan](plan-songs-photos.md) had it after phase 2).
- **DEV run [46425033782](https://github.com/kumasumit/ks-streamflix/actions/runs/46425033782)** on `d3c1eb1`: device files after about 4 minutes, all files after 6; marked failed only because GitHub gave no runner to the macOS verification.

- **Known issue, released as is** (owner, 2026-11-30: “Release, fix next”): an MKV whose Cues are listed only in a second, chained SeekHead cannot be jumped through on Android and Google TV (Media3 1.11.1 reads Cues from the first SeekHead only; “The Vvaan” and 21 more of the owner’s files). In the release notes; the fix belongs in ks-utility’s `playback-engine`, next update.

- **Candidate ks-utility `7901d6c`** (2026-11-30): TV list rows clear of the focus ring; the phone seek bar ends where it is let go; dimming past the cutout; the 2× badge below a long title. **`04ea054`** adds the pause while a player panel is open (audio, subtitles, speed, sound; not the episode list) and plays on when it closes.
- **Final candidate `6663e7e`:** as `04ea054`, but the Sound panel keeps playing. `e1385ef` (on `04ea054`) is what the owner tests; the next build differs in that only.

- **After tonight’s release, all at once in phase 2** (owner): Songs, the MKV seek fix, the TMDB logo and match, the hint for episodes in a Movies library ([Phase 2 plan](plan-phase2.md)).

## Next action

Phase 2, all at once ([plan](plan-phase2.md), “Added after the 2026-11-30 release”). First: StreamFlix’s CI triggers (not on tags or `main`; “CI phase 2” on `dev` only; a newer run cancels an older one per branch). Songs’ first module is a patch in the session notes (songs-patches/).

## DEV test server (SF-024, for tomorrow)
Owner-approved 2026-12-05, with the owner's addition: movies, series, songs and photos from `/Users/kumarsumit/Downloads/Media`.
- **Seeds.** `dev-seed.json` (in git): test owner, test viewer, fixed DEV PIN, a tiny built-in fixture library (so CI and emulators work anywhere). `dev-seed.local.json` (git-ignored, documented): four libraries from the owner's folder: Movies, TV Shows, Songs (music videos, emoji names), Photos (`Media/Images`: 12 test images, i.e. 4K landscape, portrait, square PNG, 6000×1200 panorama, 64×48 PNG, WebP, Hindi file name, no EXIF date, EXIF rotate-90 shown upright, a "Trip 2026" subfolder, and `test-12-broken.jpg`, 17 bytes, skipped with no crash and no broken tile).
- **Server.** `--seed FILE`: DEV build only, `--data` required (throwaway folder), PROD refuses it; the seed's PIN never works without the seed. The address and PIN go to the headless log and a JSON file in the data folder.
- **Read-only.** Nothing under `Media/` is written, renamed, moved or deleted; thumbnails, metadata and the database go only into `--data`. Test: file list, sizes and modification times unchanged after a scan.
- **Device tests** (Pixel, TV, Mac): "enter address" with the Mac's LAN address, the test viewer and the seed's PIN; browse all four libraries and the photo checks; play one movie, one episode, one song; then theme and Hindi. Needs SF-023 fixed first.
- Also tomorrow: SF-023 (Nearby devices question), the KU-037 cleanup and the `Why.QUARANTINE_REMAINS` mapping above.
- **`aiDevTest` rule (owner, 2026-12-05: "the same folder will be used in production … have aiDevTest to put test images which you use for testing and which are added by you, so that they are easy to identify and clean up").** `/Users/kumarsumit/Downloads/Media` is the owner's real production media; the test server only reads it. Every test file AI adds goes only under an `aiDevTest` folder (the 12 test images are in `Media/Images/aiDevTest/`, including `Trip 2026/`); never add test files anywhere else in Media. The Photos seed library points at `Media/Images`, so the `aiDevTest` folder is scanned as part of it.
- **Release checklist step:** once the tested DEV build has been released to PROD, delete the test folders and only those: `rm -rf /Users/kumarsumit/Downloads/Media/*/aiDevTest` (list them with `ls -d …/Media/*/aiDevTest` first). The owner's own files are never touched. Device tests that look for the test images are then expected to skip.
