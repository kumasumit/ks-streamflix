# 2026-12-15
- [Issues](issues.md): open items for the next release added (P3 findings of the re-review of SF-102, SF-103, SF-097, SF-100). [Progress](progress.md): 1.11.0 release candidate `cfecc47`.
- [Issues](issues.md): SF-102 fixed (documents: a stalled parser no longer fails the documents behind it; a read given up for time is retried at the next scan; the index version is 2; the scan stops before the reader); SF-103 fixed (a failed automatic update check is tried again after an hour, the daily time is kept for answered checks).
- [DEV test server](dev-test-server.md): the device round's focus guard accepts a drop-down's popup window, and a new check `profile-dropdown` covers the Settings profile drop-down (SF-096); 1.11.0 release candidate `271aaa8` checkpoint in [Progress](progress.md).

# 2026-12-14
- [Issues](issues.md), [Settings page](settings-page.md): SF-096 built (Settings drop-downs, the profile drop-down with the PIN gate, Kids label and Manage profiles, Hindi profile names in `names.json`); the spec names the Devanagari initials rule and the owner's decision (2026-12-14) that Manage profiles on a device shows where profiles are managed.
- [Settings page](settings-page.md): new, owner-approved 2026-12-14: Settings choices as drop-downs (Appearance, Server and profile, Playback, App updates), the profile drop-down (pictures, PIN locks, Kids label, Manage profiles for the owner) and optional per-language profile display names (Hindi first) stored in `names.json`.
- [DEV test server](dev-test-server.md): `DEVICES=tv` (or `NO_PIXEL=1`) runs the device round on the TV only, connected by its address, without connecting the owner's Pixel.
- [DEV test server](dev-test-server.md): device round on DEV 4ee796a, three FAILs traced to the round's checks, no app defect: `series-name` (the seed makes one shows library, renamed "TV Shows"; the My Media card shows its name and, by design, its kind "Series" under it; the check now fails only on a "Series" that is not that kind line), phone `rotate-button` (the controls hide 3 s after a touch while a video plays and the tap landed after; the check now pauses so the controls stay, taps Rotate from that dump, keeps the dump as `rotate-before.xml`, and plays on before Back), TV `crawl-hi` (SQUEEZED 'गाने' was a two-letter word on one line: the crawl's analyzer counts code points; the round now counts visible letters).
- [DEV test server](dev-test-server.md): `scripts/device-round.sh` runs the whole StreamFlix DEV device round (seeded server, generated test data, Google TV and Pixel in parallel, PASS/FAIL/SKIP per check with a screenshot) with one command; skill `streamflix-device-round`.
- [Issues](issues.md): SF-095 fixed (a library list comes back from a document where it was left, and a card whose picture was missing once asks again instead of staying a letter).
- [Issues](issues.md): SF-094 fixed (Photos album names no longer show the end of a server folder path to anyone but the owner; a clashing album is "Trip (1)" for a viewer).
- [Issues](issues.md): SF-093 fixed (a WebP profile picture is converted to JPEG, not PNG: the bundled FFmpeg has no PNG encoder, so WebP avatars were refused on the desktop apps).
- [Issues](issues.md): SF-092 fixed: the desktop client tests keep every app they make and cancel and join it before Main is reset (`TestApps.release`), after a Windows CI run failed with "Dispatchers.Main is used concurrently with setting it".
- [Issues](issues.md), [HomeHub plan](plan-homehub.md): SF-088 fixed (library routes send folder paths only to the owner); SF-089 fixed (renaming a library needs `displayName` in the body, 400 otherwise, `null` resets); SF-090 fixed (libraries are listed in the fixed order Movies, Series, Songs, Music Videos, Photos, Documents); SF-091: owner rule "a kind with no files shows nowhere, with files shows everywhere", locked by a test of tiles and shelves.
- [Issues](issues.md): SF-086 fixed (the phone's PDF toolbar wraps with small named buttons, the page number opens Go to page, the title shares the Back row in a short window); SF-087 fixed (the page number is the page filling most of the view).
- [Issues](issues.md): SF-083 fixed (a library list opens at the item last opened and focuses it on a TV, even far down); SF-084 fixed (a TV's PDF "Go to page" is a button with a picker, every toolbar control reachable with the remote); SF-085 fixed (documents open focused: first block, first sheet row or "Open in another app"; the PDF pages show a focus ring).
- [Phase 2 plan](plan-phase2.md): the phone player turns (owner-approved, item 8): upright 16:9 picture with details below, Rotate, Full screen, Lock rotation, Exit full screen, Back from full screen returns to upright, Settings, Playback, Screen rotation (Follow the phone, Landscape for video, Keep upright; English and Hindi); built on ks-utility `playback-ui` at `dev` `29c39fa`. Phone only; TV and desktop unchanged.
- [Issues](issues.md): SF-082 fixed: a race in a client test (saved server address refreshed from discovery).
- [Issues](issues.md): SF-081 fixed: the Android apps leave out every desktop native folder (`natives/**`), not only macOS's; found by the APK check on Linux CI.
- [Issues](issues.md), [Windows firewall rule](windows-firewall.md): SF-079 fixed (the document reader shows "No app on this device can open this file." when the device cannot open the file); SF-080 fixed (the server installer also removes the Windows-prompt rules and every other rule of its own program path before adding its one pair).
- [HomeHub plan](plan-homehub.md), [Issues](issues.md): the six libraries are built: the server dashboard always shows Movies, Series, Songs, Music Videos, Photos and Documents, each with Add folder (a library is emptied by removing its folders, never removed; "Not used on this server. Add a folder to use it."); "Series" (सीरीज़) is the default name of the `shows` kind; the owner can name each library (`PUT /api/v1/libraries/{id}/name`, 1 to 40 characters, DB schema 3 with migration `2.sqm`) and every client shows that name; apps and browser pages hide a library with no file; an unknown kind is refused (SF-078).
- [HomeHub plan](plan-homehub.md): PDFs are shown in the Documents viewer on every client with the OS renderers (ks-utility `5a20b88`: PDF renderers, KU-042): renderer opened only for a PDF and closed when its screen goes, pages rendered as they come into view into a bounded cache, page jump and zoom, failures in words; Android APKs carry no desktop natives (checked).
- [HomeHub plan](plan-homehub.md), [Media server plan](media-server-plan.md), [Issues](issues.md): the Documents library's server side is built as plugin `documents`: search by name and content (TXT, MD, CSV, DOCX, XLSX; SQLite FTS5; `GET /api/v1/plugins/documents/search`, with the matched snippet, per-profile library access) and first-page or text thumbnails served by `/items/{id}/image/poster` (SF-076, SF-077).
- [Issues](issues.md): SF-075 fixed: an MKV whose Tracks element comes after its Clusters is remuxed (streams copied into HLS) for Android and Google TV; desktop keeps direct play. [Media server plan](media-server-plan.md): the decision names this case.
- [Issues](issues.md): SF-074 fixed: files say "No app on this device can open this file." (not "video"), no subtitle row or "0 KB" for files, Back from an orphan file page goes to its list.
- [HomeHub plan](plan-homehub.md): owner goals for the document viewer: stable, fast to start and open, easy and pleasant to use.
- [HomeHub plan](plan-homehub.md): owner decisions: six libraries (Music Videos stays; Songs is audio and lyric videos), "Series" is the default name of the `shows` kind and each library can be renamed on the dashboard (for example "TV Shows").

- SF-073 fixed: ks-utility pinned to `f78daba` (KU-041, no StAX); the Android stopgap is removed and Word and Excel are previewed in the app on every platform.
- SF-057, SF-062 to SF-066, SF-068 fixed with regression tests; Windows firewall rules deduplicated on upgrade; Windows no longer Beta; ks-utility pinned to `dev` `1997936` (file-engine) with the release caller at `@dev` for the DEV build (Claude, taking over from neon's worker).

# 2026-12-13
- [Progress](progress.md): 1.9.0 (`f212615`: SF-069..071, My Media, Music Videos & Documents library kinds, Grid/List layout, per-season tabs) and 1.10.0 (`3992694`: profile avatars, `/plugins/users` expandable dashboard UX, client profile picker cards, Photo timeline link gated on Photos libraries) released on all platforms; all 4 hardware devices clean on production 1.10.0 (servers on Windows & Mac, clients on Lumio TV & Pixel, no DEV builds).
- [Issues](issues.md): SF-069, SF-070 and SF-071 marked shipped in 1.9.0.

# 2026-12-07
- 1.8.2 released on every platform (`progress.md`); `issues.md`: SF-068 (`anAddressSentTwiceInARowConnectsOnce` timed out once in CI on macOS, passed on rerun).
- `issues.md`: SF-061 (the server `.msi` could not be uninstalled: the firewall delete rows were scheduled before InstallInitialize, error 2762, msiexec 1603; 1.8.0 and 1.8.1 were never published; the rows moved to 3400/3401, `-Check` asserts the order, CI round-trips the production and the DEV `.msi`), and SF-062 to SF-067 (laptop findings A–D, the Mac pair file's stale address, and the ks-utility `release-verify` log item).
- `issues.md`: SF-060 (a card poster fetch failed twice on the macOS release runner with “unreachable” and no cause: the error now keeps its cause and an image request that cannot connect is tried once more).

# 2026-12-06
- `issues.md`: SF-059 (a PIN sent as soon as the Pair screen showed could be dropped; the double-Enter guard now looks at the pairing job, not the busy flag).
- `issues.md`: SF-058 (a tag built without trains A and B: `gradle.properties` now has `streamflix.trains=A,B` and `release.yml` builds both desktop apps on a tag and on a manual run with no trains; [desktop client](desktop-client.md) note below).
- README.md and README.hi.md: the Servers page's Use button and remove, and the “can’t reach” message (three tries, about 15 s) in Troubleshooting (docs only; auto-pair is DEV-only and not in the user guide).
- `issues.md`: SF-057 (Help, Check for updates does not run the check in a DEV build: known, next round). Release 1.8.0 candidate d2a65d4 moves to ks-utility v0.26.0 (tag on the tested commit `ed7c2cd`) with the release workflow back on `@main`.
- `issues.md`: SF-056 (Help opens on one click, `--dev-profile` alone says it needs a file, `--dev-pair` drops a stale same-name entry; 96 dp of room under Settings for SF-049).
- `issues.md`: SF-055 (two devices pairing at once with the fixed DEV PIN: the second no longer loses its run).
- [DEV test server](dev-test-server.md): the Mac server's seed, test media and data live in `~/aiDevTest/streamflix/`, outside the folders macOS protects.
- `issues.md`: SF-049 (Help menu drawn by Compose off macOS), SF-051 (Servers: Use button, unreachable text), SF-052 (search gives up in about 15 s), SF-053 (a cancelled request no longer clears a new one's busy flag: --dev-pair), SF-054 (update result line in view), from the laptop.
- `issues.md`: SF-044 hardened: an Error in a connection step leaves a message; a DEV step log (`ks-streamflix-dev-pair.log` in the temp folder) for the laptop run.
- `issues.md`: SF-047 (Check for updates scrolls to App updates), SF-048 (server tray item), SF-049 (maximized Settings clipped on Windows, open), SF-050 (the lock time is in the message).
- `issues.md`: SF-044 (`--dev-pair` pairs with the file's server, never spins, enters profile PINs; `--dev-profile`), SF-045 (a refused input ends the earlier slow attempt), SF-046 (TV Settings D-pad: not a fault, the focus starts on the chosen language).
- `issues.md`: SF-043 (Devanagari digits accepted as a PIN on Android, where the regex `\d` matches any Unicode digit; PIN checks now use `[0-9]`), found by the new instrumented input test on the TV.
- [KS HomeHub plan](plan-homehub.md): the five fixed libraries (Movies, Series, Songs, Photos, Documents), only these kinds, hidden when empty in clients; built in 1.9.0 (owner decisions).
- [DEV test server](dev-test-server.md): automatic pairing is compiled only into DEV builds (source sets `devPairMain` / `prodPairMain`; `scripts/check-no-dev-pairing.sh` inspects the production APKs and jars); SF-041: visible Check for updates in Settings and the desktop Help menu.
- `issues.md`: SF-035 (every seeded profile offered), SF-036 (a changed server identity fails at once), SF-037 (no duplicate saved server), SF-038 (a server that stops answering is shown offline within seconds, Play off), SF-039 (DEV installers replace an older DEV build of the same version), found on the Windows laptop.
- [DEV test server](dev-test-server.md): automatic pairing for DEV clients (`--es dev_pair`, `--dev-pair`), so tests need no typed PIN; `issues.md`: SF-034.
- [Windows firewall rule](windows-firewall.md): the server's `.msi` opens it to the local network on every profile (TCP and UDP, LocalSubnet), the owner's decision; `issues.md`: SF-033.
- `issues.md`: SF-030 (Home header squeezed on a phone: also at font scale 2), SF-031 (a stale Gradle test server, not a product fault), SF-032 (a film's title shown twice); every DEV build now runs an automated screen crawl on each device (skill `device-screen-crawl` in ks-suite-private).
- [KS HomeHub plan](plan-homehub.md): approved by the owner, for 1.9.0 behind flag H; not started. README.md and README.hi.md: the English and Hindi user guides for 1.8.0.
- `issues.md`: SF-027 (full screen and minimum size at every Windows scale), SF-028 (Hindi library titles, DEV build does not check for updates), SF-029 (sideways photo, open).
- [Device test checklist for train 2B](test-train-2b.md): new playbook; [DEV test server](dev-test-server.md): profiles and PINs in the seed, the Windows server seed.
- `issues.md`: SF-026 (old installers removed at start, quarantined update message); ks-utility pinned to `ed7c2cd` on its `dev` for the DEV builds, release caller at `@dev`.
- [DEV test server](dev-test-server.md): which Windows or Mac app to test with (the client, built with `trains=A`); `issues.md`: SF-025.
- [DEV test server](dev-test-server.md): new playbook for the seeded DEV test server (SF-024: `--seed`, fixed PIN, read-only on Media).
- `issues.md`: SF-023 and SF-024 updated.

# 2026-12-05
- `issues.md`: SF-023 (Nearby devices question covers the first launch on Android 17) and SF-024 (no seeded test account for automated device tests) logged for the next batch.

- [Progress](progress.md): 1.7.0 released; the old-installer cleanup (KU-037) is next.
- [Progress](progress.md): theme choice checkpoint and the owner hand-test list.
- [Theme choice](theme.md): new spec; the suite theme rule (System default, Light, Dark) in Settings, Appearance, Theme, in the apps and the browser pages.

# 2026-12-04

- [Issues](issues.md): the issue ledger, with SF-001 to SF-022 backfilled since 2026-11-30 and a regression test marker on each.
- [Progress](progress.md): KS StreamFlix 1.6.0 released on Android, Google TV, macOS and Windows (Beta), from `2e0e22c` on ks-utility v0.23.1.
- [Progress](progress.md): 1.6.0 candidate `4d16d23` (ks-utility v0.23.1) passed by the owner.

# 2026-12-03

- [Progress](progress.md): an episode with no season or episode number shows its title alone, not “S0 E0”.

# 2026-12-02

- [Progress](progress.md): candidate `4b20d0d` for the owner’s hand test.
- [Songs and Photos](plan-songs-photos.md), [Progress](progress.md): a song opens in the player; card titles break after dots, underscores and hyphens (emulator round 1 findings).
- [Songs and Photos](plan-songs-photos.md), [Progress](progress.md): the four song gaps on `dev` (resume position in lists, tag and TMDB titles on home cards, the cover on the lock screen, ALAC as AAC for browsers).

# 2026-12-01

- [Progress](progress.md): the green-line comparison to make on 2026-12-02.
- [Progress](progress.md): the TV round on `2a9312a` and what goes into the 2026-12-02 build.
- [Reconnecting to a paired server](reconnect.md) (new), [Home and away](endpoints.md): a paired app finds its server at a new address; after five tries it offers to pair again.
- [Progress](progress.md): the candidate moves to ks-utility `0d6f2df` (edge swipes are the system’s).
- [Progress](progress.md): the candidate moves to ks-utility `34f59e9` (one audio track names no language).
- [Progress](progress.md): the Pixel round on `66d87e0` and what is left for the owner’s hands.
- [Progress](progress.md): the emulator re-check on `68c0a27` and the hand-test list.
- [Progress](progress.md): moved to ks-utility `68c0a27` (TV subtitles clear a control bar of two rows).
- [Progress](progress.md), [Phase 2 plan](plan-phase2.md): ks-utility `fae0a69` and the Mac self-update.
- [Progress](progress.md), [Songs and Photos](plan-songs-photos.md), [Phase 2 plan](plan-phase2.md): the 1.6.0 candidate, its emulator results and the owner’s hand-test list.
- [Progress](progress.md), [Phase 2 plan](plan-phase2.md), [Songs and Photos](plan-songs-photos.md): phase 2 on `dev`: Songs, TMDB “Fix match”, leaving the player on Android.

# 2026-11-30

- [Progress](progress.md): 1.5.1 (Android, Google TV, macOS) and 1.5.2 (Windows, Beta) released.
- [Phase 2 plan](plan-phase2.md): the photo flow test’s waits.
- [Phase 2 plan](plan-phase2.md): the Mac app installs its own updates (owner).
- [Songs and Photos](plan-songs-photos.md): Songs takes audio and video songs (owner).
- [Phase 2 plan](plan-phase2.md): the phone’s brightness swipe (owner).
- [Phase 2 plan](plan-phase2.md): identifying a title and matching regional series (owner).
- [Playback engine](playback-engine.md), [Progress](progress.md): the Sound panel keeps playing (ks-utility `6663e7e`).
- [Playback engine](playback-engine.md), [Progress](progress.md): an open player panel pauses (ks-utility `04ea054`).
- [Phase 2 plan](plan-phase2.md), [Progress](progress.md): what the owner moved to after the release.
- [Progress](progress.md): moved to the candidate `7901d6c`.
- [Progress](progress.md): known issue, MKVs whose seek index is in a second SeekHead.
- [Songs and Photos](plan-songs-photos.md): Songs moves to the DEV build after the 2026-11-30 release; it uses the films’ player (owner).
- [Media server plan](media-server-plan.md), [Progress](progress.md): series of one name chosen by audio language; findings of the owner’s hand test.
- [Progress](progress.md), [Playback engine](playback-engine.md): the retest of `9e4a10a`, the notification shade decision and ks-utility `d3c1eb1`.
- [Episode page](episode-page.md), [Playback engine](playback-engine.md), [Progress](progress.md): video quality labels and the fixes from the `f5182a2` round, on ks-utility `aad7ac5`.
- [Progress](progress.md): moved to the release candidate `0b0e1f71`; TV results of `baef2a6`.
- [Progress](progress.md): moved to ks-utility `1b91319`.
- [Playback engine](playback-engine.md), [Episode page](episode-page.md), [Progress](progress.md): fixes from the `e69104c` test round, on ks-utility `db817e2`.
- [Progress](progress.md): test results of `e69104c` on the TV, Pixel and Mac.
- [Episode page](episode-page.md), [Playback engine](playback-engine.md), [Progress](progress.md): the episode page choices built on ks-utility `a5c9998`; leaving pauses in the app switcher too.
- [Playback engine](playback-engine.md), [Progress](progress.md): playback pauses at once when the app is left.
- [Episode page](episode-page.md), [Progress](progress.md): approved audio and subtitle buttons recorded; test results of `623fd40` and the fixes for the next build.
- [Progress](progress.md): the server can be renamed in its window.
- [Progress](progress.md): TV test findings; resume under 30 s and player track names fixed.
- [Progress](progress.md): Original is the default sound; the update check is a switch; server renaming from the apps asked for.
- [Progress](progress.md): track lists show the language only, numbered when several.
- [Playback engine](playback-engine.md), [Progress](progress.md): the shared Sound panel replaces StreamFlix’s sound options; Samsung and LG dropped.
- [Playback engine](playback-engine.md), [Dependencies](dependencies.md), [Progress](progress.md): the phone and TV player moved to ks-utility’s shared screen.
- [Phase 2](plan-phase2.md): faster release order (owner): phase 1, 2A on the shared player screen, 2B to 2D together, 2E.
- [Progress](progress.md): phase 1 candidate `8d78b77` installed on the TV, Pixel and Mac for the owner’s test.
- [Validation evidence](validation.md): tests added for unauthorised range requests, revocation of an open remote stream, 2,000 files of one size and a server app with no playback library.
- [Measurements and Jellyfin benchmark](benchmarks.md): method, scripts and an empty results table.
- [Progress](progress.md): shared player screen approved; the TV player’s own controls switched off behind `TV_CONTROLS`.
- [Progress](progress.md): “Open in KS JaiPlayer” removed; one shared playback screen with JaiPlayer asked for.
- [Progress](progress.md): TV player episode and transport buttons, clock and end time built; Search on the home screen; Search and Home kept out of the player.
- [Progress](progress.md): TV player buttons (with Search and Home), clock and end time asked for and put on hold until ks-download-manager has a release.
- [Progress](progress.md): playback speeds are now the owner’s list (0.25, 0.5, then 1 to 4 in steps of 0.25) in the phone, TV and desktop apps.* **Update**: [Progress](progress.md): Previous episode, Next episode and a Watched box on an item’s page (owner).
* **Update**: [Desktop client](desktop-client.md): the engine's fixes at ks-utility `a51ba7b` adopted.
* **Update**: [Desktop client](desktop-client.md): DEV builds with both desktop apps through the release workflow's `trains` input.
* **Added**: [Windows firewall rule](windows-firewall.md) (decision B7); [Drives](drives.md) and [Constraints](constraints.md) follow.
* **Update**: decisions B1 to B4 and B6 are built: [Media server plan](media-server-plan.md) and [Playback engine](playback-engine.md) (conversion files need a credential or key), [Secure storage](secure-storage.md) and [Desktop client](desktop-client.md) (plain files removed), [Backup and restore](backup-restore.md), [Browser remote](browser-remote.md) (name check), [Pairing by QR code](qr-pairing.md) (its own flag), [Validation evidence](validation.md) (V7, B1, B6) and [Progress](progress.md).
* **Update**: [Phase 2](plan-phase2.md): decisions B1 to B5 during the build (orchestrator).
* **Added**: [Validation evidence](validation.md), part of train 2E: 52 lines, 14 passed by automated test, none by a device check alone, 38 open.
* **Update**: [Overview](overview.md), [Media server plan](media-server-plan.md) and the README match the code (Netty, SQLDelight, bundled FFmpeg, the playback engine, pairing, platform tags, phase 2 behind flags).
* **Added**: [Browser remote access](browser-remote.md), the last part of train 2D built behind flag D with acme4j 5.1.0 (new dependency, server apps only); DNS-01 and dynamic DNS updates need a decision; [Dependencies](dependencies.md), [Remote access](remote-listener.md), [Home and away](endpoints.md) and [Progress](progress.md) follow.
* **Added**: [Home and away](endpoints.md) and [Reaching the server through a VPN](vpn-guide.md), the second part of train 2D built behind flag D with no new dependency; [Remote access, the server side](remote-listener.md) (now on IPv6 too), [Several servers](several-servers.md) and [Progress](progress.md) follow.
* **Added**: [Remote access, the server side](remote-listener.md), the first part of train 2D built behind flag D (needs B) with no new dependency; [Device names and permissions](device-permissions.md) and [Progress](progress.md) follow.
* **Added**: [Drives, moved servers and network shares](drives.md), the rest of train 2C built behind flag C with no new dependency, except the Windows firewall rule, which is not built; [Backup, restore and moving a server](backup-restore.md) and [Progress](progress.md) follow.
* **Added**: [Backup, restore and moving a server](backup-restore.md), the first two items of train 2C, built behind flag C with no new dependency; [Keys and credentials in the secure store](secure-storage.md) and [Progress](progress.md) follow.
* **Added**: [Administration from the home network](network-admin.md), the last item of train 2B, built behind flag B with no new dependency; [Keys and credentials in the secure store](secure-storage.md) and [Progress](progress.md) follow.
* **Added**: [Keys and credentials in the secure store](secure-storage.md), the fifth item of train 2B (Keychain, DPAPI, Android Keystore), built behind flag B with no new dependency; [Desktop client](desktop-client.md), [Several servers](several-servers.md) and [Progress](progress.md) follow.
* **Added**: [Several servers per client](several-servers.md), the fourth item of train 2B, built behind flag B with no new dependency; [Progress](progress.md) follows.
* **Added**: [Device names and permissions](device-permissions.md), the third item of train 2B, built behind flag B; [Viewing profiles](viewing-profiles.md) and [Progress](progress.md) follow.
* **Added**: [Pairing by QR code](qr-pairing.md), the second item of train 2B, built behind flag B with no new dependency; [Progress](progress.md) follows.
* **Update**: [Progress](progress.md): a removed user's watch history now goes with them.
* **Added**: [Viewing profiles](viewing-profiles.md), the first item of train 2B, built behind flag B; [Progress](progress.md) follows.
* **Update**: [Phase 2](plan-phase2.md) (orchestrator): how old and new apps learn about updates; [Progress](progress.md) follows.
* **Update**: [Progress](progress.md): Skip and Next episode in the browser pages; what is left of train 2A.
* **Update**: [Progress](progress.md): CI also builds and tests with the phase 2 flags on (`ci-phase2.yml`), without release files.
* **Added**: [Desktop client](desktop-client.md), built behind flag A; [Progress](progress.md), [Dependencies](dependencies.md), [App updates](app-updates.md) and [DEV builds](dev-variant.md) updated. No new third-party library: the macOS and Windows client takes libVLC and JNA with ks-utility's playback engine.
* **Update**: [Phase 2](plan-phase2.md): names and identities of the Server and the desktop client (orchestrator).
* **Update**: [Progress](progress.md): the media session, Picture-in-Picture and the Watch Next row are built behind flag A; limits and decisions to confirm.
* **Update**: [Progress](progress.md): night checks, the startup fix, and the test files added.
* **Update**: [Progress](progress.md): Skip intro, Skip recap and Next episode are built behind flag A; what is open and the decisions to confirm.
* **Update**: [Progress](progress.md): the TV home screen’s focus return is fixed.
* **Update**: [Progress](progress.md) and [Playback engine](playback-engine.md): phase 2 starts (owner); build flags, pinned playback, capabilities and the conversion retry; what phase 1 skipped and where it is built.
* **Added**: [Skip intro and Next episode](plan-skip-intro-next.md), approved for phase 2 train 2A; [Phase 2](plan-phase2.md) includes it.
* **Update**: [Songs and Photos libraries](plan-songs-photos.md) (SP4a, SP6a, SP9, SP9a, SP9b); [Progress](progress.md): phone videos, the download rule, and the owner’s order to start phase 2 on `dev` without releasing.

# 2026-11-29
* **Update**: [Songs and Photos libraries](plan-songs-photos.md): JPEG, not WebP (orchestrator); [Progress](progress.md): dashboard albums, location and download settings, cache limits, RAW previews.
* **Update**: [Songs and Photos libraries](plan-songs-photos.md) SP9a and SP9b (orchestrator); [Progress](progress.md): photo screens in the phone and TV apps.
* **Update**: [Progress](progress.md): photo dates, albums and the timeline on the server.
* **Added**: [Phase 2 plan](plan-phase2.md), approved by the owner. [Songs and Photos](plan-songs-photos.md) SP5a: age limits don’t apply to photos. [Progress](progress.md) follows.
* **Update**: [Songs and Photos libraries](plan-songs-photos.md): Photos moves into phase 1 (owner); [Progress](progress.md), [Constraints](constraints.md) and [Media server plan](media-server-plan.md) follow the first Photos build; the phase 2 authorization is recorded.
* **Added**: [Songs and Photos libraries](plan-songs-photos.md), approved by the owner.
* **Update**: [Constraints](constraints.md) and [Progress](progress.md): the owner can rename the server on the dashboard.
* **Update**: [Constraints](constraints.md) and [Progress](progress.md): Windows releases as a beta on CI evidence (owner), with its known limits.
* **Update**: [Progress](progress.md) and [Dependencies](dependencies.md): macOS is Apple silicon only; the playback engine move and what a production release still needs.
* **Update**: [Playback engine](playback-engine.md) and [Dependencies](dependencies.md): the player engine comes from ks-utility (`com.ks:playback-engine`); the `ks-jaiplayer` submodule is removed (owner: "switch first").
* **Update**: [Progress](progress.md): test round on `0568abf`, its fixes and the phase 2 list.
* **Update**: [Progress](progress.md), [Media server plan](media-server-plan.md) and [Playback engine](playback-engine.md): the next build from the owner's device tests (series cards, player controls, revocation, the `frame-posters` plugin, six-month TMDB cache).
* **Update**: [Progress](progress.md): device name at pairing and Back from Change server, from the owner's test; Songs and Photos after phase 1.
* **Update**: [Constraints](constraints.md) and [Progress](progress.md): folder access on macOS (scan reports what it cannot open and keeps those items), folder browsing on the dashboard, the Movies kind and device names, from the owner's Mac test.
* **Update**: [Playback engine](playback-engine.md) and [Phase 1](plan-phase1-security.md): the `ks-jaiplayer` pin moves to `playback-v1.0.0` (`1f2fb25`); [Progress](progress.md) records the checks.
* **Update**: [Phase 1](plan-phase1-security.md): backup and restore recorded as an owner-accepted known gap, to come in a later phase. [Progress](progress.md): phase 1 DEV build checkpoint.
* **Update**: [Constraints](constraints.md): Android 17 discovery, pairing and playback verified on the Pixel 11 over Wi-Fi.
* **Update**: [Constraints](constraints.md): the Android apps declare and request Android 17's local network permission.
* **Update**: `ks-utility` moved to `v0.20.0` (release checks; the DEV rehearsal refused the old pin).
* **Update**: [Constraints](constraints.md): network, ports and discovery as built (investigation), the Android 17 local network permission gap, and what is only proposed.
* **Update**: README, [constraints](constraints.md), [dev variant](dev-variant.md), [media server plan](media-server-plan.md), [per-platform plan](plan-per-platform.md), [dependencies](dependencies.md) and [Phase 1](plan-phase1-security.md) follow phase 1; the open review items are listed in the phase 1 plan.
* **Update**: [Phase 1](plan-phase1-security.md) transcoding: the encoder is found at start by a test encode; Quick Sync is no longer tried (not built) and `libx264` only if an installed FFmpeg lists it; the software fallback is in the bundle (VideoToolbox with software allowed on macOS, Media Foundation on Windows), and a clear error says when video cannot be converted. The bundled-FFmpeg test checks the software fallback encodes.
* **Update**: [Phase 1](plan-phase1-security.md) external drives: items of a missing folder are unavailable (apps, browser; hidden from home rows), a moved or renamed file keeps its item and watch progress (size and hash of first and last 1 MB), a folder is found again by its volume (macOS volume UUID, Windows volume serial), and folder-watch notices drives within 10 s.
* **Update**: [Phase 1](plan-phase1-security.md) clients: the phone and TV apps pair by PIN over TLS and pin the server key for the whole process (the playback module included), keep the credential under an Android Keystore key, and refuse cleartext; the dashboard has Devices (pair, revoke) and a menu-bar / tray item opens it with a single-use token.
* **Update**: [Phase 1](plan-phase1-security.md) server: persistent identity and TLS-only network listener (Netty), loopback-only setup and pages, single-use dashboard token, CSRF, J-PAKE PIN pairing, device credentials, revocation closing open streams, device-bound stream links and transcode sessions. New dependencies: `ktor-server-netty` (CIO has no TLS), Bouncy Castle `bcprov`/`bcpkix` 1.82 (certificate, J-PAKE).
* **Added**: [Phase 1 plan](plan-phase1-security.md): scope from the approved architecture review. [Progress](progress.md): active, phase 1.
- progress: StreamFlix paused (owner) until JaiPlayer is stable and StreamFlix is authorized; pull request #1 stays open.
- progress: DEV build 1.5.0 at `e060e8a` (pin `be62c80`, detail screen fix), rechecked on the TV and the Pixel; CI passes at `26b1923`.
* **Update**: [Playback engine](playback-engine.md): the `ks-jaiplayer` pin moves to `be62c80` (HLS in the module); StreamFlix declares no Media3 library of its own. The detail screen puts Play and Resume first and scrolls the subtitle row sideways.
- progress: DEV build 1.5.0 (player on JaiPlayer's playback module) checked on the Pixel 11 and the Lumio TV; findings outside the player recorded.
* **Update**: [DEV builds side by side](dev-variant.md): a production build takes its version from the tag only, and a check after each release packaging task fails the release build before publishing when a built file reports `-dev` or another version (after JaiPlayer 1.12.0 shipped with a DEV version).
* **Added**: [Playback engine on the phone and Google TV](playback-engine.md): the built-in player runs on KS JaiPlayer's playback module (new first-party dependency `com.ks.jaiplayer:playback`, submodule `ks-jaiplayer/` at `a926a89`; no new third-party library; FFmpeg AC-3 / E-AC-3 decoder, LGPL-2.1; APK +1.2 MB). [Dependencies](dependencies.md) lists it.
- [JaiPlayer plan](plan-jaiplayer-default.md): on hold for good (owner): the built-in player runs on JaiPlayer’s playback module; no hand-off.

# 2026-11-28
- progress and [JaiPlayer plan](plan-jaiplayer-default.md): StreamFlix paused (owner); the hand-off plan is on hold; next, JaiPlayer's playback module once authorized.
- progress: JaiPlayer is released first (owner); next, the JaiPlayer default-player plan after 1.12.0. Pull request #1 stays open.
- progress: CI passes at `7809943`; the session moved from the Warp CLI to the desktop app.

* **Update**: [Recorded measurements](quality-budgets.md): why the installer figures differ.
* **Update**: [DEV builds side by side](dev-variant.md), [Constraints](constraints.md) and `CLAUDE.md`: a DEV build does not turn start at login on by itself.
* **Update**: [App updates](app-updates.md): a DEV build's Settings shows its DEV version.
* **Update**: [Recorded measurements](quality-budgets.md) (was Quality budgets): by the owner's decision sizes and speeds are reported and no longer fail the build; stability tests stay. [Constraints](constraints.md), the [Media server plan](media-server-plan.md), the other plans and `CLAUDE.md` follow.
* **Update**: [DEV builds side by side](dev-variant.md): a DEV server's browser pages say DEV in the title and header.
* **Added**: [DEV builds side by side with production](dev-variant.md): the DEV variant, built into the apps.
* **Update**: `ks-utility` moved to `v0.19.0`; `release.yml` names the production and `DEV_*` signing secrets.
* **Update**: [Per-platform optimization plan](plan-per-platform.md): releases follow the suite release cycle.
* **Added**: [Progress](progress.md): the checkpoint the suite working method requires.
* **Update**: [Constraints](constraints.md), [Media server plan](media-server-plan.md) and `CLAUDE.md`: releases follow the suite release cycle (DEV build, the owner's manual test, explicit approval), replacing "build, test, release, no waiting".
* **Added**: [KS JaiPlayer as the default player](plan-jaiplayer-default.md): plan for playing through KS JaiPlayer by default (fallbacks, the DEV variant, future asks of JaiPlayer); waits for the owner's approval, no code changed.
* **Update**: The owner approved [KS JaiPlayer as the default player](plan-jaiplayer-default.md); it is built when StreamFlix becomes the active app.

# 2026-11-27

* **Update**: `ks-utility` moved to `v0.18.4`.
* **Update**: `ks-utility` moved to `v0.18.3`.
* **Update**: `ks-utility` moved to `v0.18.1`.
* **Update**: `ks-utility` moved to `v0.18.0`; `release.yml` and `ks-utility-bump.yml` call ks-utility's shared workflows `@main`, which always equals its newest release, so only the code pin moves; no `KS_WORKFLOWS_TOKEN` (owner's decision).
* **Update**: `ks-utility` moved from `v0.16.0` to `v0.17.0`; `release.yml` and `ks-utility-bump.yml` call it `@v0.17.0`.
* **Update**: `ks-utility` moved from `v0.15.0` to `v0.16.0` (ks-suite-check also checks the shared-workflow refs); `release.yml` and `ks-utility-bump.yml` call ks-utility `@v0.16.0`, and the bump passes `KS_WORKFLOWS_TOKEN` so automatic moves also update those calls.
* **Update**: The release workflow is ks-utility's `@v0.15.0` (with ks-suite-check), `.github/workflows/ks-utility-bump.yml` moves ks-utility to its newest tag by itself, and the desktop updater installs through `DesktopInstaller` ([App updates](app-updates.md)).
* **Update**: `ks-utility` moved from `v0.14.0` to `v0.15.0` (DesktopInstaller, ks-suite-check, the bump workflow).
* **Update**: App icons (suite rule): the phone and Google TV apps have an adaptive launcher icon with a monochrome layer and a round icon (`mipmap-anydpi-v26`); the desktop window shows the app icon instead of the framework's default. The TV banner, the menu-bar/tray icon and the dmg/msi icons were already the app's own.
* **Update**: FFmpeg is bundled in the desktop apps (v1.4.0; [Constraints](constraints.md), [Per-platform optimization plan](plan-per-platform.md) step 4): FFmpeg 9.1 from its official source, LGPL only; the dmg grows 75.6 → 81.0 MB and its budget is 85 MB ([Quality budgets](quality-budgets.md)).
* **Update**: [Quality budgets](quality-budgets.md): the API p95 counts the fastest of five rounds (shared Windows runners measured 45–223 ms in one run); the budgets are unchanged.
* **Update**: The owner approved the [music](plan-music.md), [photos](plan-photos.md), [live TV](plan-live-tv.md), [casting](plan-casting.md) and [remote access](plan-remote-access.md) plans; the open questions in live TV, casting and remote access are asked when each build starts.
* **Update**: The opt-in test against the real TMDB (it needed the owner's API key) is removed, at the owner's request; the TMDB plugin is still tested against a stand-in server ([Media server plan](media-server-plan.md)). Users still enter their own TMDB key for the plugin.
* **Update**: TV focus fixes (v1.3.1): the home screen's first focus goes to the first card on screen once every row has loaded, never moves by itself after that, and comes back to the card in the row it was opened from; Settings focuses the chosen language, also after choosing one. `HomeSection` gained `items` and a focus target in `Content`.

# 2026-11-26

* **Update**: `ks-utility` moved from `v0.13.2` to `v0.14.0` (newest tag before each release). Links to the suite repository now say `kumasumit/ks-suite` (renamed).
* **Update**: [Quality budgets](quality-budgets.md): `speed.api.p95Ms.windows=150` (owner's decision); other systems keep 100 ms.
* **Update**: The desktop server runs until Quit (v1.3.0, [Per-platform optimization plan](plan-per-platform.md) step 3; [Constraints](constraints.md)): menu-bar / notification-area item, start at login on by default, the computer stays awake while someone watches.
* **Update**: `ks-utility` moved from `v0.10.0` to `v0.13.2` (owner-approved Hindi terms); the TMDB page's Hindi text says शीर्षक instead of टाइटल.
* **Update**: [Constraints](constraints.md): build, test, release, no waiting (suite rule): tested changes ship with the next tag, no approval before tagging; the plans now say the same.
* **Update**: Versioning per platform (v1.2.0, the bridge release): `ks-utility` moved from `v0.9.0` to `v0.10.0`; `release.yml` takes platform tags (`android-`, `google-tv-`, `mac-`, `windows-vX.Y.Z`) and a rehearsal `platform`; each build's version is the higher of its own and the plain tag; the updaters read the release list ([App updates](app-updates.md), [Per-platform optimization plan](plan-per-platform.md)).
* **Update**: The repository moved to the GitHub account `kumasumit`: links, the release workflow's ks-utility reference, the submodule URL and the updater's repository changed; [App updates](app-updates.md) says copies up to v1.1.0 update once by hand.

# 2026-11-25

* **Update**: [Per-platform optimization plan](plan-per-platform.md): versioning per platform is back (owner, suite rule "Platform tags"); v1.2.0 is the bridge release. [Quality budgets](quality-budgets.md): the API p95 is measured in five rounds and the median round counts.
* **Update**: [Per-platform optimization plan](plan-per-platform.md): the per-platform versioning step removed; one version for every platform (KS-Suite rule).
* **Update**: [Per-platform optimization plan](plan-per-platform.md) approved by the owner: one version for all builds, FFmpeg bundled, start at login on by default, Continue watching on the Google TV home screen, `media3-session`; step 1 (the phone/TV split) built.
* **Update**: Phone and Google TV are separate apps (v1.1.0): [Media server plan](media-server-plan.md) ("v1.1.0", decision 2), [Constraints](constraints.md), [Overview](overview.md), [App updates](app-updates.md).
* **Creation**: [Per-platform optimization plan](plan-per-platform.md), a draft for the owner's approval: an audit of each build today and what changes per OS (KS-Suite rule "Each platform build is optimized for its OS").
* **Update**: `ks-utility` moved from `v0.6.0` to `v0.9.0` (more languages, the translation tools; [ks-utility translation tools](https://github.com/kumasumit/ks-utility/blob/main/specs/translating.md)).

# 2026-11-24

* **Update**: [Media server plan](media-server-plan.md), "After v1.0.0": ks-utility v0.6.0 (Translator, `lang.mjs compose`, release workflow v0.6.0); v1.0.1 stays one APK with an update checker that asks for the Google TV file on a TV, the phone/TV split follows in the next release; real PGS burn-in test; `stream.mp4` for browsers without HLS; opt-in real-TMDB test. Gradle 9.6 delegate warnings removed from the build files.
* **Creation**: plans for the owner's approval: [Music](plan-music.md), [Photos](plan-photos.md), [Live TV and recording](plan-live-tv.md), [Casting](plan-casting.md), [Remote access](plan-remote-access.md).
* **Update**: Stage 6 built ([Media server plan](media-server-plan.md), "Stage notes"): `.dmg` and `.msi` with icons and SQLite trimmed to one OS; release workflow with the desktop modules; CI on Linux, Windows (install, start, uninstall) and macOS; [App updates](app-updates.md) built in all four apps (`app-update` plugin; Android checks package and signer); [Quality budgets](quality-budgets.md): budgets lowered, new `size.installer.macMb`. No new library.

# 2026-11-23

* **Update**: Stage 5 built ([Media server plan](media-server-plan.md), "Stage notes"): core access rules (checked by the API, every plugin and the browser pages), user management and library removal for plugins; server plugins `users` (users, libraries per user, age limits from `.nfo` certifications, own password change, owner page) and `folder-watch`; [Constraints](constraints.md) gained the access rule; new budget `speed.folderWatch.detectMs` in [Quality budgets](quality-budgets.md). No new library.
* **Update**: Stage 4 built ([Media server plan](media-server-plan.md), "Stage notes"): server and app plugins `transcode` (direct play, remux or transcode to HLS from a device profile; whole VOD playlist with FFmpeg restarted on a seek; hardware H.264 encoder; limits and clean-up; burn-in of picture subtitles), the browser watch page uses it; new budget `speed.transcode.firstSegmentMs` in [Quality budgets](quality-budgets.md). New dependency: Media3's HLS module (`media3-exoplayer-hls`, Apache-2.0) in the Android app.
* **Update**: Stage 3 built ([Media server plan](media-server-plan.md), "Stage notes"): core extension points for metadata providers (merged details, resized and cached images) and owner settings pages; `shared/ffmpeg`; server plugins `local-metadata`, `tmdb`, `media-info`, `subtitles`; app plugins `metadata`, `media-info`, `subtitles`; posters and subtitles in the browser pages; [Quality budgets](quality-budgets.md) stage 3 measurements. No new library. FFmpeg installed on the owner's Mac with Homebrew (owner's OK) for testing.
* **Update**: Stage 2 built ([Media server plan](media-server-plan.md), "Stage notes"): server plugins `watch-state` and `discovery`, signed stream links, `shared/client`, `shared/desktop`, the one APK in `mobile/android` + `tv/google-tv`; the empty `app/` skeleton removed; the release workflow builds `:mobile:android`.
* **Update**: [Quality budgets](quality-budgets.md): new `size.desktop.maxMb`; the size check now measures the server, the desktop app and the release APK; stage 2 measurements.
* **Update**: [Dependencies](dependencies.md) gained, for the apps: Compose Multiplatform (runtime, foundation, ui, material3, resources), the multiplatform lifecycle ViewModel, Media3 ExoPlayer and its Compose UI, activity-compose, kotlinx-coroutines-swing/android. Compose Desktop's Material 2 is excluded.
* **Update**: Stage 1 built: the server core (`shared/api`, `shared/server`), the `web` plugin and the macOS and Windows entry points; [Quality budgets](quality-budgets.md) has the first measurements; [Overview](overview.md) says stage 1 is built.
* **Update**: [Dependencies](dependencies.md) gained, with the owner's approval of the plan: Ktor (server core, CIO, content negotiation, partial content, auth, status pages), SQLDelight with its SQLite driver, kotlinx.serialization, kotlinx.coroutines, SLF4J simple (desktop apps only). Ktor's HTTP client and Kotlin reflection are excluded.
* **Creation**: [Quality budgets](quality-budgets.md) added: stability, app size and speed as numbers the build checks (owner's rule).
* **Update**: [Media server plan](media-server-plan.md): modern architecture by the owner's choice: Ktor with coroutines, SQLDelight, one Kotlin Multiplatform + Compose Multiplatform client module; replaces the JDK HTTP server.
* **Update**: [Media server plan](media-server-plan.md): a bare-minimum core in every app, every other feature a compiled-in plugin (owner's decision), with the plugin list and stages.
* **Update**: [Overview](overview.md) and [Constraints](constraints.md) follow the approved plan: server on macOS and Windows, one APK for Android and Google TV, server constraints added.
* **Creation**: [Media server plan](media-server-plan.md) added and approved by the owner (one APK for Android and Google TV): StreamFlix as a home media server with four apps (macOS and Windows: server with a desktop window; Android and Google TV: clients) and browser pages; Jellyfin's docs and repo.jellyfin.org as a feature reference only.
* **Update**: Release: `.github/workflows/release.yml` now calls ks-utility's shared release workflow (`kotlin-app-release.yml@v0.4.0`, [spec](https://github.com/kumasumit/ks-utility/blob/main/specs/release-workflow.md)): one workflow for every Kotlin app, with a rehearsal input, pinned actions, signature checks, build-provenance attestations and `gh` publishing.
* **Creation**: [App updates](app-updates.md) added: the suite's shared app-update behaviour (daily GitHub check with a switch, Check for updates, download, SHA-256 and signer checks, PackageInstaller) with ks-utility `v0.3.0`; not built yet.
* **Update**: `ks-utility` moved to `v0.3.0`.

# 2026-11-21

* **Update**: [Dependencies](dependencies.md): `ks-utility` added as a git submodule for shared generic utilities.
* **Initialization**: `specs/` created as an Open Knowledge Format (OKF) v0.2 bundle with this log and `index.md`.
* **Creation**: [Overview](overview.md), [Constraints](constraints.md) added as drafts, from `README.md` and `CLAUDE.md`.
* **Creation**: [Dependencies](dependencies.md) added: third-party dependencies are kept to the minimum.
