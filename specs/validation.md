---
type: Reference
title: Validation evidence
description: "Phase 2, train 2E: every line of the architecture review's validation plan and every acceptance criterion of trains 2A to 2D, with today's evidence and what is still open."
tags: [validation, testing, security, phase-2]
---

# Validation evidence

State on 2026-11-30, `dev` at `a40b48e` with the tests added since for V6, V10, V21 and V23, for [train 2E](plan-phase2.md#train-2e-validation-measurements-and-clean-up). The lines come from the validation plan of the approved [architecture review](https://claude.ai/artifact/PK2iv4m18GzNCWxrhX4R1j) and from the [phase 2 plan](plan-phase2.md) and [Skip intro and Next episode](plan-skip-intro-next.md). This page records evidence only: nothing was run on a device or a network to write it. Lines V7, V8, B1 and B6 were brought up to date for decisions B1, B2 and B6 (local tests on the Mac, not yet in CI).

## How to read it

| Status | Meaning |
|---|---|
| **Auto** | Passed by automated test: the criterion asks nothing more than the test shows |
| **Device** | Passed by a recorded device check that covers the whole criterion |
| **Open** | Not proven. The last column says what is needed, even where a part is already shown |

A test with a fake, a stand-in or loopback proves the code, not real hardware, a real network or a real service. A line that names one of those stays open.

## Counts

| Table | Lines | Auto | Device | Open |
|---|---|---|---|---|
| Validation plan | 24 | 4 | 0 | 20 |
| Train 2A, skip intro included | 13 | 6 | 0 | 7 |
| Train 2B | 6 | 4 | 0 | 2 |
| Train 2C | 3 | 1 | 0 | 2 |
| Train 2D | 6 | 1 | 0 | 5 |
| **All** | **52** | **16** | **0** | **36** |

## Where the tests run

- **[CI run 46329640044](https://github.com/kumasumit/ks-streamflix/actions/runs/46329640044)** (flags off) and **[CI phase 2 run 46329640222](https://github.com/kumasumit/ks-streamflix/actions/runs/46329640222)** (flags A to D): Linux, macOS and Windows jobs passed at `a40b48e`.
- Linux runs `check` for every module, with FFmpeg. In CI phase 2, macOS and Windows run only the modules named in `ci-phase2.yml`: server, client, desktop, secrets, TMDB, network-admin, backup, remote-access, browser-remote and the desktop client (with real libVLC playback, no window or sound). The users, QR pairing, web and playback-marks tests run on Linux only.
- Tests that need FFmpeg return without checking when it is missing. `DiskImageDriveTest` does the same where disk images cannot be mounted; whether it mounted them in CI was not checked.
- Engine tests named "ks-utility" live in the submodule at `0a3adb7`; its [Playback engine run 46283580498](https://github.com/kumasumit/ks-utility/actions/runs/46283580498) passed. This repository's CI does not run them.
- Device checks are in [Progress](progress.md) and [Constraints](constraints.md). Most are of older commits and of builds with the flags off; each line says which.

Test classes are in the `src/*test*` folders of: `shared/server` (`ServerApiTest`, `SecurityTest`, `SecureStorageTest`, `DriveTest`, `LocateDriveTest`, `DiskImageDriveTest`, `SpeedMeasurementTest`), `shared/pairing` (`PairingTest`), `shared/secrets`, `shared/ffmpeg` (`FfmpegTest`, `BundledFfmpegChecks`), `shared/plugins/<id>`, `shared/client` (`commonTest`, `desktopTest`), `shared/desktop-client`, `desktop/mac` and `desktop/windows` (`BundledFfmpegTest`).

## Validation plan

| # | Line and when it is accepted | Evidence today | Status | Needed |
|---|---|---|---|---|
| V1 | **J-PAKE on Android and desktop:** the same exchange succeeds across both; a wrong PIN fails with nothing on the wire to guess offline | `PairingTest` (JVM only); `SecurityTest` "wrong PINs fail, three end the pairing…". Device: Pixel 11 paired by PIN with the Mac at `87adf53`; wrong PIN tried on a Mac test server (`0568abf`) | Open | A wire capture or written review for offline guessing; repeat Android pairing on the release build |
| V2 | **Bouncy Castle impact:** size and licence reported; the owner approves or chooses QR only | Licence in [Dependencies](dependencies.md). APK totals reported, not Bouncy Castle's share | Open | Report its share of the APK after R8 and of the server; owner's answer |
| V3 | **QR pairing security:** a spent or expired code never pairs; the server's identity is checked before any secret is sent | [Protocol](qr-pairing.md). `QrPairingTest.aRightCodePairsOnceAndTheCredentialWorks`, `anExpiredCodeNeverPairs`, `anOldChallengeIsRefused`, `aProofIsGoodOnlyOnTheConnectionItsChallengeCameOn`, `aServerWithAnotherKeyGetsNothing`, `theDeviceRefusesTheServerBeforeProvingAnything` (loopback) | Auto | The plan's review in Chat is not recorded. A photographed code pairs until used or expired (documented limit) |
| V4 | **TLS pinning in Media3:** plays with the right key; refuses another on the first and every later request | No Android pinning test here or in ks-utility. TV emulator, flag A: an AC-3 film played direct | Open | Pixel and Lumio TV with flag A: play, then swap the server key before and during playback |
| V5 | **TLS pinning in libVLC:** the same two results, no verification switched off | `ClientFlowTest.playsDirectRemuxedAndConvertedThroughTheEngineOnThePinnedKeyOnly` (real libVLC, macOS and Windows CI, loopback; another key refused when opening); later requests: ks-utility `PinnedProxyTest.refusesAnotherKeyOnTheFirstAndLaterRequests`, `playlistsComeBackThroughItWithEverySegmentAndKey`, `VlcPinnedPlaybackTest` | Auto | Installed apps are covered by A2 |
| V6 | **Authenticated range requests:** every range request carries valid authorization against a server that refuses others | `ServerApiTest.setupSignInLibraryScanAndStream` (401 without or with a wrong key); `ClientFlowTest` seeks with the sign-in header (desktop); ks-utility `PinnedProxyTest.passesTheWholeFileAndRangesOn`; `SecurityTest` "a range request without valid authorization gets nothing from the network listener" | Open | Seek check on the Android engine with flag A on a device |
| V7 | **Authenticated HLS:** playlist and each segment require authorization; a segment fetched without it is refused | `TranscodePluginTest.aConversionsFilesNeedItsDevicesCredentialOrKeyNeverTheIdAlone` (credential and key; the ID alone, another device, another conversion's key, an item's link, expiry, renewal, revocation), `thisComputersPagesPlayWithTheirCookie`; `RemoteAccessTest.conversionsWorkAwayFromHomeAndStopWithRemoteAccess`; `BrowserRemoteTest.conversionsBelongToOneSignInAndEndWithIt` | Auto | The apps' players on devices with this server are unchecked |
| V8 | **Identity persistence and recovery:** survives restart and upgrade; restore without the export forces pairing again | `SecureStorageTest.thePasswordIsMovedAndTheIdentityStaysTheSame`; `BackupTest.backUpWipeAndRestoreOnTheSameAndOnAnotherComputer`, `theEncryptedExportMovesTheServerWithItsDevicesAndKeys` (fake secure store) | Open | Upgrade an installed server (Mac and Windows) and check server ID and a paired device |
| V9 | **Key rotation:** paired clients follow a signed new key; an unsigned one is refused | Not built: no rotation code or test | Open | Decide whether to build it |
| V10 | **Stream revocation:** new requests refused at once, open connections closed within 15 s, in direct, remux and transcode, local and remote | Direct, local: `SecurityTest` "revoking a device refuses its next request and closes its open stream within 15 seconds". `ProfilesTest.profileSessionsEndWithTimeRevocationAndRemoval`; `RemoteAccessTest.onlyPairedDevicesAllowedToConnectRemotelyAreAnswered` (refused after revocation), `revokingADeviceEndsItsOpenRemoteStreamsWithin15Seconds`; a conversion’s files are refused after revocation (`TranscodePluginTest.aConversionsFilesNeedItsDevicesCredentialOrKeyNeverTheIdAlone`). Emulators and Pixel: revocation returned to pairing | Open | A test that revokes while a remuxed or transcoded connection is open; the same on a device from another network |
| V11 | **Native remote without public certificates:** a paired phone on mobile data plays through a forwarded port; another key there is refused | `RemoteAccessTest`, `HomeAwayTest.aServerWithAnotherKeyAtAStoredAddressGetsNoCredential`, `PinnedAddressTest.anotherKeyAtAnAddressIsToldNothing` (loopback) | Open | Phone on mobile data, real router, forwarded port |
| V12 | **Dynamic public IP:** clear "can't reach" message; recovery at home or by DDNS | `HomeAwayTest.theSearchBacksOffGivesUpAfterFiveMinutesAndTriesAgainWhenAsked`, `theAppFollowsTheServerAwayAndBackHomeFirst` (stand-in addresses). DDNS updating not built | Open | Change the real address while a phone is away |
| V13 | **Public IPv6:** direct connection where both ends have it; the wizard reports when one does not | `RemoteAccessTest.thePortAlsoAnswersOnIpv6` (`::1`), `theChecksUseOnlyWhatIsTypedAndThisComputersAdapters`. The wizard sees only the server's side | Open | Server and phone on real IPv6, and one end without |
| V14 | **CGNAT detection limits:** the wizard never says "works" without the outside test | `RemoteAccessTest.theWizardSavesTheAddressAndWarnsWithoutClaimingItWorks`, `verifiedOnlyOnceAnAllowedDeviceCameInFromTheInternet`. Known hole ([Home and away](endpoints.md#limits-and-decisions-to-confirm)): with only a name typed, a router loop-back from home could count as verified | Open | Close or accept the hole; try behind real CGNAT |
| V15 | **IP-address certificates:** issued and renewed unattended for a week; browsers accept it | `BrowserRemoteTest.anInternetAddressGetsAShortLivedCertificate`, `theCertificateRenewsUnattendedForAWeekWithoutEndingConnections` (fake ACME server, simulated week) | Open | Real Let's Encrypt, forwarded port 80, a real week, Safari, Chrome and Firefox |
| V16 | **DDNS integration:** two providers behind one interface; updates within minutes | Not built ([Browser remote](browser-remote.md#not-built-needs-a-decision)) | Open | Owner or orchestrator chooses providers, or drops it |
| V17 | **FFmpeg encoders:** only working ones tried on Mac and Windows hardware; missing ones reported | `FfmpegTest.theEncoderIsTheHardwareOneThenSoftwareThenNone`; both `BundledFfmpegTest`s on CI virtual machines. Device: VideoToolbox on the owner's Mac (stages 4 and 6) | Open | Windows PC with its graphics hardware (NVENC, AMF or Media Foundation) |
| V18 | **FFmpeg licensing:** licence files and source address ship in both installers | `BundledFfmpegChecks` (macOS and Windows CI): no GPL or non-free parts, `LICENSE.txt` and `SOURCE.txt` in the bundle folder | Open | Check both files inside the installed `.dmg` and `.msi`; notices for the Windows MinGW libraries |
| V19 | **macOS file watching:** idle CPU for an hour on 2,000 items, reported | None | Open | The one-hour measurement on the Mac |
| V20 | **Windows drive identity:** a changed drive letter or port needs no user action | `DriveTest` "a folder is found again when its volume is mounted elsewhere" (simulated volume) | Open | Windows PC and USB drive ([checklist](drives.md#validation), steps 4 and 5) |
| V21 | **Media identity after moves:** progress follows renamed and moved files; no false match among 2,000 items | `DriveTest` "a renamed or moved file keeps its item…", "a different file with the same size is not taken for a moved one" (a few files), "among 2000 files of one size none is taken for another" (1,000 replaced, 250 moved). Mac test server, `0568abf`: rename and move kept progress | Auto | |
| V22 | **Desktop playback size:** measured size replaces the 50 MB estimate | Local macOS build: client `.dmg` 85.6 MB, app 169 MB, libVLC part 46 MB ([Desktop client](desktop-client.md#sizes-macos-2026-11-30-local-build)) | Open | Windows measurement |
| V23 | **Server-only install size:** no playback library present; size reported | Local macOS build with flag A: server `.dmg` 94.3 MB. `check` fails if either server app’s libraries include a playback engine (`macServerHasNoPlayer`, `windowsServerHasNoPlayer`). (CI sizes at `a40b48e`, flags off: `.dmg` 98.0 MB, `.msi` 101.8 MB) | Open | Windows size with flag A; check the installed server's libraries on both |
| V24 | **Backup and restore:** library, history and profiles return, on the same and another computer; identity rules hold | `BackupTest.backUpWipeAndRestoreOnTheSameAndOnAnotherComputer` (a second folder stands for the other computer), `theEncryptedExportMovesTheServerWithItsDevicesAndKeys` | Open | A real second computer, Windows and macOS |

## Train 2A

| # | Criterion | Evidence today | Status | Needed |
|---|---|---|---|---|
| A1 | Android, Google TV, macOS and Windows play direct, remuxed and converted media through the engine over the pinned connection | Desktop: `ClientFlowTest.playsDirectRemuxedAndConvertedThroughTheEngineOnThePinnedKeyOnly` (CI, loopback, no window). TV emulator, flag A: direct AC-3 and a converted HEVC HDR file | Open | All four apps on real devices with flag A, all three ways; the desktop window has never been seen on screen |
| A2 | Each refuses a server with another key on the first and every later request, ranges and HLS segments included | Desktop: as V5, and `ClientFlowTest.pairsByPinAndSendsNoRequestToAServerWithAnotherKey`. Android: none | Open | As V4, and the installed desktop clients |
| A3 | A server-only install has no playback library (installer size report) | As V23 | Open | As V23 |
| A4 | The desktop client plays Dolby and HDR as JaiPlayer does on the same Mac | The engine does not read a network stream's HDR information ([Desktop client](desktop-client.md#limits-and-open-items)) | Open | Engine fix in ks-utility, then side by side by eye and ear |
| S1 | Intro found in at least 9 of 10 episodes, within 2 s | `PlaybackMarksPluginTest.aSeasonsIntroAndCreditsAreFound` (generated sound, short episodes) | Open | A real season |
| S2 | An "Intro" chapter gives the button its times | `PlaybackMarksPluginTest.chaptersAndTheOwnersMarks`; `PlayGuideTest.theSkipButtonShowsDuringTheIntroFadesAndReturns`. TV emulator: skipped from a chapter | Auto | |
| S3 | Skip intro lands within 1 s after the intro on the TV, the Pixel and the Mac | None on a device | Open | Time it on all three |
| S4 | No intro found, no button | `PlaybackMarksPluginTest.chaptersAndTheOwnersMarks`; `PlayGuideTest` | Auto | |
| S5 | Next episode card at the credits, 10 s countdown, Watch credits cancels, none after the last episode | `PlayGuideTest.theCardCountsDownAtTheCreditsAndPlaysTheNext`, `watchCreditsCancelsAndSeekingBackStartsOver`, `withoutAutoPlayTheCardOnlyOffersAndTheLastEpisodeHasNone`; `PlayerControllerTest.theNextEpisodeCardCountsDownAndTheEndLeadsOn` | Auto | Remote focus and the card on devices are unchecked beyond the TV emulator |
| S6 | "Are you still watching?" after three episodes without input | `NextEpisodeFlowTest.episodesFollowOneAnotherAndAskAfterThreeUntouched`; `PlayerControllerTest.stillWatchingHoldsTheVideo` | Auto | |
| S7 | Detection never runs while someone streams; a season is analysed within the budgets | First half: `PlaybackMarksPluginTest.nothingRunsWhileSomeoneIsWatching` (does not start while busy) | Open | Time and CPU of a real season on the Mac |
| S8 | The owner's dashboard marks override detected ones | `PlaybackMarksPluginTest.chaptersAndTheOwnersMarks` | Auto | |
| S9 | Every new text in English and Hindi | The language-file check (`checkLanguageFiles`, part of `check`) in CI | Auto | |

## Train 2B

| # | Criterion | Evidence today | Status | Needed |
|---|---|---|---|---|
| B1 | A phone and the TV pair by PIN (owner, 2026-11-30; QR is off) | `ServersTest.twoServersPairedByPinKeepTheirOwnKeysAndCredentials`, `PairingTest`; `QrPairFlowTest.aTvAndABuildWithoutTheTrainOrTheFlagTakeNoLinks` | Open | PIN pairing on the Pixel and the TV with flag B |
| B2 | A spent or expired QR code never pairs | `QrPairingTest.aRightCodePairsOnceAndTheCredentialWorks`, `anExpiredCodeNeverPairs` | Auto | |
| B3 | Selecting a profile cannot widen access | `ProfilesTest.choosingAProfileNeverWidensWhatTheDeviceMayUse`; `DevicePermissionsTest.aDeviceGetsNothingOfALibraryItMayNotSee` | Auto | Browser sign-in on the server computer ignores profile PINs (open with the orchestrator) |
| B4 | History survives the migration from users | `ProfilesTest.usersBecomeProfilesAndTheDataOpensWithAndWithoutThem` | Auto | |
| B5 | Two servers switch without pairing again | `SeveralServersTest.twoServersSwitchWithoutPairingAgainEachWithItsOwnFocusAndWatchNext`; `ServersTest.twoServersPairedByPinKeepTheirOwnKeysAndCredentials` (two real servers, loopback) | Auto | Screens unchecked on devices |
| B6 | No key or credential is in a plain file | `SecureStorageTest.thePasswordIsMovedAndTheIdentityStaysTheSame`, `afterTheMoveNothingCanReplaceTheIdentity`, `ProtectedSecretsTest`, `ProtectedSettingsTest`, `ClientStorageTest` (fake store); `SecureStoreTest.theSystemStoreGivesBackWhatItKept` (DPAPI on Windows CI; macOS where the Keychain answers) | Open | Check installed Mac and Windows apps and an Android device |

## Train 2C

| # | Criterion | Evidence today | Status | Needed |
|---|---|---|---|---|
| C1 | Back up, wipe and restore, on the same and another computer, bring back libraries, history and profiles | As V24 | Open | As V24; the [real-drive checklist](drives.md#validation) |
| C2 | Without the passphrase, devices pair again | `BackupTest.backUpWipeAndRestoreOnTheSameAndOnAnotherComputer` (new identity, no devices) | Auto | |
| C3 | A restored copy and the old server running together are detected and refused by clients | `MovedServerTest.twoRunningCopiesAreRefusedUntilTheOldOneIsShutDown` (two servers on loopback, stand-in discovery) | Open | Two computers on a real network |

## Train 2D

| # | Criterion | Evidence today | Status | Needed |
|---|---|---|---|---|
| D1 | A paired phone on mobile data plays through a forwarded port | Loopback only (V11) | Open | Phone, mobile data, router |
| D2 | A server with another key at that address is refused | `HomeAwayTest.aServerWithAnotherKeyAtAStoredAddressGetsNoCredential`, `PinnedAddressTest.anotherKeyAtAnAddressIsToldNothing` (loopback) | Open | Part of the D1 run |
| D3 | Turning remote access off ends remote sessions within 15 s while home playback goes on | `RemoteAccessTest.stopRemoteAccessEndsRemoteStreamsWithin15SecondsAndHomePlaysOn`, `conversionsWorkAwayFromHomeAndStopWithRemoteAccess` (loopback listeners) | Auto | The menu bar and tray items are unchecked by hand |
| D4 | A browser outside the home plays with a valid certificate | `BrowserRemoteTest.orderingByAcmeOpensThePortWithACertificateABrowserTrusts` (fake authority) | Open | As V15, from outside |
| D5 | The certificate renews for a week unattended | Simulated week (V15) | Open | A real week |
| D6 | UPnP stays off unless the owner turns it on | UPnP is not built; the dashboard only advises on it. No test of the network traffic | Open | Check the router's port list on a real network |

## Rest of train 2E

Not counted above, all open: the measurements on the Mac and an old Windows laptop; the measurements and Jellyfin benchmark runs (scripts and method ready: [Measurements and Jellyfin benchmark](benchmarks.md)); hardware decoding and HEVC output (not built, waiting for the measurements); documents that still contradict the code (`CLAUDE.md`, [Constraints](constraints.md), [Playback engine](playback-engine.md)).
