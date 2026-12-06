---
type: Reference
title: Issues
description: The ledger of KS StreamFlix issues found since 2026-11-30, each with the commit that fixed it and the regression test that keeps it fixed.
tags: [issues, testing, regression]
---

# Issues

The ledger follows the suite's [issue tracking](https://github.com/kumasumit/ks-suite/blob/dev/specs/issue-tracking.md) rule: prefix `SF`, newest first, one line per issue. Rows before SF-023 were backfilled on 2026-12-04 from the git history of 2026-11-30 to 2026-12-03; their Found time is the time of the fixing commit (the issue was found at or shortly before it). “Fixed in” names the first release that carries the fix.

| ID | Found | Platform | Issue | Status | Fixed in | Test |
|---|---|---|---|---|---|---|
| SF-025 | 2026-12-06 10:30 | Windows 11 (125%) | The Windows DEV app tested was the server app (the build without `trains=A`): it opened on “Sign in to <this PC>” and typing the Mac server’s address said “Can’t reach the server” (a server app speaks plain HTTP, and has no pairing). The window also had no minimum size and F11 did nothing | fixed | dev, next build | [ServerAppConnectTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/ServerAppConnectTest.kt); the client for Windows is built with the DEV run input `trains=A` ([desktop client](desktop-client.md)) |
| SF-024 | 2026-12-05 --:-- | all (test setup) | Automated device tests cannot pass pairing or sign-in, so Theme, Hindi and every screen after Connect are untested on the Pixel, TV and Mac | fixed | dev, next build | [DevSeedTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/server/src/test/kotlin/com/ks/streamflix/server/DevSeedTest.kt); how to run: [DEV test server](dev-test-server.md) |
| SF-023 | 2026-12-05 --:-- | Android (Pixel 11, Android 17) | Right after the upgrade to 1.7.0 the first launch shows the system question “Allow KS StreamFlix to find, connect to and determine the relative position of nearby devices?” before anything else, covering the Connect screen | fixed | dev, next build | [LocalNetworkQuestionTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/LocalNetworkQuestionTest.kt), [ConnectScreenSizeTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/ConnectScreenSizeTest.kt) |
| SF-022 | 2026-12-03 06:07 | all | An episode with no season or episode number showed “S0 E0” | fixed | 4763c42, 1.6.0 | [DisplayTitleTest.aFileWithNoNumbersShowsItsTitleAlone](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/commonTest/kotlin/com/ks/streamflix/client/DisplayTitleTest.kt) |
| SF-021 | 2026-12-02 09:17 | all | Long card titles with dots, underscores or hyphens did not wrap | fixed | d77ed20, 1.6.0 | [BreakableNameTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/commonTest/kotlin/com/ks/streamflix/client/BreakableNameTest.kt) |
| SF-020 | 2026-12-02 09:17 | Android, Google TV | A song opened from a home card played without its artist and album | fixed | d77ed20, 1.6.0 | [SongsPluginTest.albumsArtistsFoldersCoversAndPlaylists](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/plugins/songs/src/test/kotlin/com/ks/streamflix/plugins/songs/SongsPluginTest.kt) |
| SF-019 | 2026-12-02 08:09 | Android, Google TV | The shared player’s Fit/Fill button and the app’s own both showed | manual | 3647abb, 1.6.0 | manual: a button on the player screen, needs a device ([hand checks](#hand-checks)) |
| SF-018 | 2026-12-01 22:50 | all | A paired server that moved to a new address was not found; the app never offered to pair again | fixed | 46eb534, 1.6.0 | [ChangedAddressTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/ChangedAddressTest.kt) |
| SF-017 | 2026-12-01 09:15 | server | Songs did not play from their own file in browsers (converted or refused); song counts wrong; repeat-off icon not faint | fixed | c3021c4, 1.6.0 | [TranscodePluginTest.aSongPlaysFromItsOwnFileInABrowser](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/plugins/transcode/src/test/kotlin/com/ks/streamflix/plugins/transcode/TranscodePluginTest.kt) (the count and icon are on screen: [hand checks](#hand-checks)) |
| SF-016 | 2026-12-01 08:48 | Android, Google TV | Songs showed track numbers outside albums; the add button had no name for a screen reader | manual | e6cbbe1, 1.6.0 | manual: Compose screen text, needs a device ([hand checks](#hand-checks)) |
| SF-015 | 2026-12-01 08:41 | Android | After Home or the app switcher the video played on by itself | fixed | 43466bb, 1.6.0 | [AwayPauseTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/AwayPauseTest.kt) |
| SF-014 | 2026-12-01 08:24 | macOS, Windows | The Settings screen did not use the whole desktop window | manual | 5ecf323, 1.6.0 | manual: window layout ([hand checks](#hand-checks)) |
| SF-013 | 2026-11-30 22:01 | Windows | The release check found no app folder (the installer build did not write it), so `windows-v1.5.1` published nothing | manual | dfdc71f, windows 1.5.2 | manual: checked by the Windows release check in CI, not a unit test |
| SF-012 | 2026-11-30 19:03 | macOS, Windows | The server window’s Rename button had no outline | manual | 8247ad4, 1.5.1 | manual: how a button looks ([hand checks](#hand-checks)) |
| SF-011 | 2026-11-30 19:00 | server | A series named “Love” took another series’ pictures (TMDB’s first result) | fixed | abb7030, 1.5.1 | [TmdbPluginTest.aSeriesOfTheSameNameIsChosenByTheFilesLanguage](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/plugins/tmdb/src/test/kotlin/com/ks/streamflix/plugins/tmdb/TmdbPluginTest.kt) |
| SF-010 | 2026-11-30 17:11 | all | The episode page lost Previous and Next after the player moved to another episode | fixed | 63e5830, 1.5.1 | [AppFlowTest.thePlayersEpisodesAndSearch](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/AppFlowTest.kt) |
| SF-009 | 2026-11-30 17:11 | server | A file held back by macOS’s folder question made the request wait with no explanation | fixed | 63e5830, 1.5.1 | [PromptlyTest.aFileHeldBackIsReportedInsteadOfWaitedFor](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/server/src/test/kotlin/com/ks/streamflix/server/PromptlyTest.kt) |
| SF-008 | 2026-11-30 17:11 | Android, Google TV | The app switcher kept the video playing | fixed | 63e5830, 1.5.1 | [AwayPauseTest.beingToldTwiceStillPlaysOn](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/AwayPauseTest.kt) |
| SF-007 | 2026-11-30 17:11 | Android, Google TV | A subtitle inside the video file was listed twice | fixed | 63e5830, 1.5.1 | [ServerEpisodesTest.aSubtitleInsideTheFileIsListedOnce](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/ServerEpisodesTest.kt) |
| SF-006 | 2026-11-30 17:11 | Android, Google TV | The chosen audio was lost when a subtitle was loaded | fixed | 63e5830, 1.5.1 | [ServerEpisodesTest.aSubtitleChosenInsideTheFileIsFoundByPlaceAndLanguage](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/ServerEpisodesTest.kt) |
| SF-005 | 2026-11-30 16:12 | Android, Google TV | Playback did not pause when the app was left, and did not play on at the return | fixed | b2d90ee, 1.5.1 | [AwayPauseTest.afterTheShadeItPlaysOnByItself](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/AwayPauseTest.kt) |
| SF-004 | 2026-11-30 14:37 | Android, Google TV | The next episode did not keep the chosen audio and subtitle | fixed | 597c781, 1.5.1 | [ServerEpisodesTest.theChosenAudioAndSubtitleCarryOverByName](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/androidHostTest/kotlin/com/ks/streamflix/client/ServerEpisodesTest.kt) |
| SF-003 | 2026-11-30 14:30 | Android, Google TV | Resuming under 30 s in started from the beginning instead of where chosen | manual | 5dd59dc, 1.5.1 | manual: needs a real player on a device ([hand checks](#hand-checks)) |
| SF-002 | 2026-11-30 14:04 | Android, Google TV | The player’s audio and subtitle lists showed the file’s labels; equal tracks had the same name | fixed | 9880fec, 5dd59dc, 1.5.1 | [TrackNamesTest](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/client/src/desktopTest/kotlin/com/ks/streamflix/client/TrackNamesTest.kt) |
| SF-001 | 2026-11-30 02:26 | server | A removed user’s watch history stayed, and the next user with the same ID saw it | fixed | 09ce582, 1.5.1 | [WatchStatePluginTest.aRemovedUsersHistoryDoesNotPassToTheNextOne](https://github.com/kumasumit/ks-streamflix/blob/dev/shared/plugins/watch-state/src/test/kotlin/com/ks/streamflix/plugins/watchstate/WatchStatePluginTest.kt) |

## Hand checks

For the `manual` rows, on the next DEV build:

- SF-003: on the TV, start a film, leave at under 30 s, open it again and choose Resume: it starts exactly there.
- SF-012: the server window’s Rename button has an outline.
- SF-014: the Settings screen fills the desktop window.
- SF-016: in an album the songs show track numbers, in a playlist or folder they do not; a screen reader names the “+” button.
- SF-017: a library card shows its song count; the repeat-off icon in the song player is faint.
- SF-019: the player shows one Fit/Fill button.
