---
type: Playbook
title: DEV test server (seeded, for device tests)
description: How to start the seeded DEV test server (SF-024) so the Pixel, Google TV, Mac and Windows clients can be tested past pairing and sign-in.
tags: [dev, testing, seed, devices, sf-024]
---

# DEV test server

Device tests cannot use the owner's accounts or the production server (suite rule), so a DEV build of the server can start from a **seed**: a test owner, a test viewer, a fixed pairing PIN and libraries. It exists only in DEV builds.

## Seed files
- `dev-seed.json` (in git): owner `dev-owner`, viewer `dev-viewer`, PIN, and a tiny fixture library in `dev-seed/fixture/` (four libraries; the video files are tiny stand-ins, so the lists show but nothing plays). Works anywhere, in CI and with emulators.
- `dev-seed.local.json` (git-ignored, per computer): the same shape, with the owner's real folders as four libraries: Movies, TV Shows, Songs and Photos (`Media/Images`, which holds `aiDevTest/`).
- **Mac, no folder prompt (owner, 2026-12-06):** macOS asks again for Downloads access for every new DEV binary, so the Mac server's test seed and data live outside the protected folders: `~/aiDevTest/streamflix/` holds `dev-seed.json` (git-ignored copy of the local seed, mode 600, with the PINs), `Media/` (a small set copied from the real libraries: the `aiDevTest` movies, two episodes, four songs, the images; never the whole real library) and `data/` (pass `--data ~/aiDevTest/streamflix/data --seed ~/aiDevTest/streamflix/dev-seed.json`). A fresh data folder is a new server identity: devices pair again from its `dev-test-server.json`.
- Library `kind` is `movies`, `shows`, `songs` or `photos`. A folder may be absolute, `~/…`, or relative to the seed file. A library whose folder is missing is skipped with a log line.

## Run (headless, on the Mac)
```bash
./gradlew -PksVariant=dev :desktop:mac:run --args="--headless --seed dev-seed.local.json --data <throwaway folder> --bind <LAN address>"
```
The DEV app (or `:desktop:mac:run` with `-PksVariant=dev`) takes the same flags.

Rules:
- `--seed` works in DEV builds only (a production server stops with an error) and needs `--data`, a throwaway folder: never under `Media/`.
- Read-only on the media: files are only read. Thumbnails, metadata and the database go into `--data`. Test: `DevSeedTest` (file list, sizes and modification times unchanged after a scan).
- The PIN is fixed for the viewer, never expires and reopens after each use. It exists only while the server runs with the seed.

## Connecting a client
The log line `DEV TEST SERVER: enter address …` and the file `dev-test-server.json` in the data folder give the address (the Mac's LAN address and DEV port), the viewer name and the PIN. In a DEV client: **Connect to a server**, "Server address" (or "Find servers"), then pair with the PIN (the test viewer). The owner can also sign in on the Mac with the seed's owner name and password.

## Seed with profiles (train B)
`profiles` in the seed lists further viewing profiles (`name`, `password`, optional `pin`); a `pin` (4 to 8 digits) is set through the administrator's own route once the server runs, and only where profiles exist (a build with train B). The viewer may have a `pin` too. The profile PINs are written to `dev-test-server.json` beside the pairing PIN.

## Automatic pairing
 (SF-034, owner: "I want the testing to be fully automated")

The code exists only in a DEV build: `shared/client/src/devPairMain` is compiled when `-PksVariant=dev`, production compiles `prodPairMain`'s empty function, and `scripts/check-no-dev-pairing.sh` (run by prepush) finds no `DevAutoPair` or `DevPairFile` class in the production APKs and jars. Its tests are in `devPairTest` (run by prepush with the DEV property).

No one types a PIN in a test: a DEV client pairs from the test server's `dev-test-server.json` (the file `--seed` writes next to its data; it holds the addresses, the fixed PIN, the viewer's name and the server id).
- **Android and Google TV:** `adb shell am start -n com.ks.streamflix.dev/com.ks.streamflix.android.MainActivity --es dev_pair "$(cat dev-test-server.json)"`.
- **Profiles:** `--dev-profile <name>` (Android and TV: `--es dev_profile <name>`) opens that profile after pairing; its PIN is read from the file's `profilePins`. DEV builds only.
- **Mac and Windows client:** `--dev-pair <file>` (Mac: `open -n "KS StreamFlix DEV.app" --args --dev-pair <file>`) or the variable `STREAMFLIX_DEV_PAIR`.
- The client connects to the first address, checks that the server is a DEV server **and** has the id named in the file (any other server is refused before a PIN is tried), pairs with the PIN exactly as the PIN screen would, saves the server, and watches as the file's viewer (a profile without a PIN).
- **Production clients ignore it completely** (`AppViewModel.devAutoPair` returns at once unless the build is the DEV variant: application ID ending `.dev`, or the DEV desktop variant); nothing is contacted. The code is in the shared module of every build, behind that variant check, not compiled out: a build-time strip would need a second source set. A normal server cannot be paired this way: its PIN and id differ from the file's.
- Tests: `DevAutoPairTest`, `DevPairArgumentTest`.

## The Windows test server
`dev-seed.windows.json` has relative folders (`aiDevTest/Movies`, `aiDevTest/Songs`, `aiDevTest/Photos`: six small test files). Put the seed and its `aiDevTest` folder together, for example in `C:\ks-windows-test\`, then start the installed server app (DEV, machine-wide install) from PowerShell:

```powershell
& "C:\Program Files\KS StreamFlix Server DEV\KS StreamFlix Server DEV.exe" --seed C:\ks-windows-test\dev-seed.windows.json --data C:\ks-windows-test\data
```
Add `--headless` to run without the window. The first start asks Windows to allow the network (private networks). The address and PINs are in `C:\ks-windows-test\data\dev-test-server.json`.

## Which Windows or Mac app to test with
A device test needs the **client** (it pairs by PIN). The DEV build's default desktop app is the **server** app, which opens on “Sign in to <this PC>” and reaches only its own computer (SF-025). Build the client with the DEV run input `trains=A` (`gh workflow run release.yml --ref dev -f version=X.Y.Z -f platform=windows -f trains=A`): it gives `KS StreamFlix Client DEV` (per-user install, no administrator prompt) next to the server app.

## The device round (one command)
`scripts/device-round.sh <folder of verified DEV build files>` (or `-r <Release DEV run id>`, which downloads through `../scripts/gh-ks.sh` and checks `SHA256SUMS`) verifies a DEV build on the Google TV and the Pixel in about 10 minutes, with no hand work (owner, 2026-12-14: "the development process has to be fast"):
1. seeds generated test data in `~/aiDevTest/sf-round` only (a 12-page PDF, a password PDF, an old `.doc`, DOCX, XLSX, TXT, MD, CSV with unique words, a photo, a song, two short H.264 clips by ffmpeg); the Slow Horses episode is used where it is (`~/aiDevTest/sf-075/TV`), never copied;
2. installs the folder's server `.dmg` as the DEV server app in `~/Applications/aiDevTest` (only when the build changed; faster and more reliable than Gradle, which other sessions keep busy; `SERVER=source` runs `./gradlew -PksVariant=dev :desktop:mac:run`) and starts it headless with the seed; renames Series to "TV Shows";
3. installs the DEV apk on both devices and pairs them from `dev-test-server.json` (the DEV auto-pair), in parallel;
4. runs `scripts/device-round/device-checks.sh` on both devices in parallel: Home tiles, the custom Series name, documents (previews, old `.doc`, password PDF, PDF page, page move, indicator against the page, toolbar by D-pad on the TV, toolbar inside the screen in portrait and landscape on the phone, list place after Back on the TV), a clip and Slow Horses play, the phone's rotation Settings, Rotate button and Back, an English and a Hindi screen crawl, a logcat scan;
5. prints PASS, FAIL or SKIP per check with a screenshot path, exits 1 on any FAIL, stops the server, leaves the DEV apps installed and restores the devices' stay-awake and rotation settings. `TV_SERIAL=skip` or `PIXEL_SERIAL=skip` leaves a device out. `DEVICES=tv` (or `NO_PIXEL=1`, or `PIXEL_SERIAL=skip`) runs on the TV only: it connects the TV by its address (`TV_SERIAL`) and never runs `../scripts/adb-devices.sh`, so the owner's Pixel is never connected or touched.
The focus guard accepts a drop-down's list (a popup window the focus line names "Pop-Up Window", without the package) when the app is the resumed activity; the check `profile-dropdown` (SF-096) opens Settings, then the Profile drop-down, and expects the seed's profiles with the current one checked and no "Manage profiles" for a viewer, and Back closing it unchanged. `ONLY=profile` runs it alone.
Results and screenshots: `build/device-round/<time>/`. Know-how: skill `streamflix-device-round` in `ks-suite-private/skills/`.

## Cleanup
Test files added by AI live only in `Media/*/aiDevTest` and are deleted after the PROD release ([progress](progress.md#dev-test-server-sf-024-for-tomorrow)).
