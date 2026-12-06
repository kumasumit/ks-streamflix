---
type: Playbook
title: Device test checklist for train 2B
description: What the device testers check for phase 2 train B (profiles, pairing, several servers, secure storage, administration from the home network), against the seeded Mac and Windows test servers.
tags: [testing, devices, phase-2, train-b, profiles, pairing, several-servers]
---

# Device test checklist, train 2B

Taken from [phase 2](plan-phase2.md), train 2B "Accepted when", and the specs for [viewing profiles](viewing-profiles.md), [several servers](several-servers.md), [device permissions](device-permissions.md), [secure storage](secure-storage.md), [QR pairing](qr-pairing.md) and [administration from the home network](network-admin.md). Servers: the seeded [DEV test servers](dev-test-server.md). Build: DEV builds with `trains=A,B` and `flags=QR`.

**QR (owner, 2026-12-06):** the owner decision of 2026-11-30 (phase 2 B6, "No QR for now") kept QR off and pairs by PIN everywhere. These DEV builds switch the QR flag on only to test it; the release still follows the owner's choice. Where a case says QR, a build without `flags=QR` shows no QR page, which is the expected "off" result.

Test names and PINs: names come from the seed (`dev-owner`, `dev-viewer`, profile `dev-kid`); the PINs are in `dev-test-server.json` in each server's data folder, never in a message. The Mac server is `192.168.1.3:8752`; the Windows server's address is in its own `dev-test-server.json`.

## Matrix

| Client | Mac server | Windows server |
|---|---|---|
| Pixel (phone) | all cases | pairing, switching both ways, profiles |
| Google TV | all cases (PIN only; no camera) | optional |
| Mac client | all cases | pairing, switching both ways, profiles |
| Windows client | all cases | optional |

## 1. Pairing
1. Phone: pair by PIN as `dev-viewer`. Wrong PIN three times: the window closes and the seeded PIN comes back (DEV only); a new try with the right PIN pairs.
2. TV: pair by PIN (the remote's digits), as the same viewer.
3. Phone: pair by QR (server dashboard, Devices, QR; scan with the phone's camera or paste the link on a desktop client). **A spent QR (used once) never pairs again. A QR left over five minutes never pairs.** A QR of another server never pairs here.
4. A client that sees another server's key at a saved address refuses it before sending anything.

## 2. Profiles
1. After pairing, "Who's watching?" lists only the profile the device was paired for.
2. In the dashboard (Profiles) tick `dev-kid` for this device: the list now shows both. Choosing `dev-kid` asks its PIN; a wrong PIN five times locks it for five minutes.
3. **Picking a profile never widens access:** a profile limited to some libraries (or an age limit) sees only those, on every client, also by typing item addresses; a profile the device may not use is refused before its PIN is read.
4. Leaving the app idle 30 minutes, choosing again, removing the profile from the device, or changing its PIN ends the profile session; the next request asks again.
5. History survives: watch two minutes of a film as `dev-viewer`, restart the server, update the app over the old one: Continue Watching and the position are still there (profiles are the old users, with the same IDs).

## 3. Several servers
1. Pair the Mac server, then add the Windows server (Settings, Servers, Add; "Find servers" or its address). Both stay in the list.
2. **Switch between them without pairing again,** in both directions, on the phone and the Mac client. A switch ends the profile session; "Who's watching?" asks again.
3. Each server keeps its own profile choice and focus; removing one asks first, leaves the other, and does not revoke the device on the server.
4. Revoke the device on one server in the dashboard: only that server asks to pair again.
5. TV: Watch Next entries open the right server first.

## 4. Secure storage (no key or credential in a plain file)
1. Mac client and server: after the first start of a train-B build, the credentials and the server key are in the Keychain (`com.ks.streamflix(.client)(.dev).keys`), and the plain `credential*`, `identity` key files are gone from the data folders. If the move failed, the dashboard says so and the plain file stays (that case is a finding).
2. Windows client and server: the same with DPAPI; no `credential-*` file with readable content.
3. Android: the credential is sealed with the Android Keystore key (the app's data holds no plain token).
4. Search the data folders for the PIN, a password and a token string: none appears.

## 5. Administration from the home network (off by default)
1. Dashboard, "Administration from the home network": off. From another computer, `https://<server>:8752/home-admin` answers "not found".
2. Set a passphrase (15 to 200 characters), turn on. From a computer on the home network: sign in; scan a library, rename the server, revoke a device, sign out. Nothing else is offered: no users, profiles, PINs, folders, pairing.
3. Five wrong passphrases lock that address for 15 minutes, even for the right one. A user's password or a profile PIN never opens it.
4. Turn it off (or set a new passphrase): open sessions end at once. A paired device's credential opens nothing here.
5. It never answers outside the home network.

## 6. Every screen: size and layout
Per the [responsive rule](https://github.com/kumasumit/ks-suite/blob/dev/specs/responsive-ui.md): resize the desktop clients from their minimum (480×360 dp) to full screen (F11); phone portrait and landscape, font scale 200%; TV from 43 to 100 inch. Nothing cut off on Connect, Pairing, Who's watching, Servers, Settings.

## Record
Each finding gets an ID in [issues](issues.md) (prefix SF) with the time it was found, and a regression test in the fix.
