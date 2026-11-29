---
type: Specification
title: Device names and permissions
description: "Phase 2, build flag B: the administrator renames a paired device and limits which profiles and libraries it may use and whether it may connect remotely; the server enforces it."
tags: [devices, security, phase-2, flag-b]
---

# Device names and permissions

Third item of [train 2B](plan-phase2.md), behind `Trains.B`. With the flag off nothing changes: no routes, no dashboard fields, no limit applied.

## Rules

Only the administrator (the owner on the server computer) changes them, on the dashboard's profiles page, one form per device.

| Setting | Default | Meaning |
|---|---|---|
| Name | given at pairing | 1 to 64 characters; shown on the dashboard, in the device list and in the app's Settings |
| Profiles | the paired one | As in [Viewing profiles](viewing-profiles.md); the same stored list |
| Libraries | all (also later ones) | Or only the ticked ones, possibly none. A device sees a library only when **both** its profile and the device allow it, so it never widens a profile; it limits the owner's profile too |
| Remote access | off | Stored and shown. Used only by [train 2D’s remote listener](remote-listener.md) |

## Enforcement

- The limit travels with the user of every device request (`User.onlyLibraries`, never sent) into the core's access check, ahead of the owner's "sees everything". So lists, items, details, pictures, streams, links, conversions and plugin routes answer "not found", as for any hidden item. Stream links and conversions made earlier are checked again on each request.
- Taking a library away closes the device's open answers at once (the suite's limit: 15 seconds). A player asks again for what is still allowed. A running FFmpeg conversion serves nothing more and ends when idle.
- A photo album with nothing the device may see is not listed to it, not even its name.
- With flag B, adding, scanning and removing libraries from the browser pages needs a session on the server computer, never a device (the owner's profile included).
- **Train 2D:** its [remote listener](remote-listener.md) asks `Core.mayConnectRemotely(device)` on every request and closes the device's remote connections when the answer turns false. It is false for an unknown device, with nothing saved, and with the flag off.

## API

`/api/v1/plugins/users/profiles/devices/{id}`, administrator only: `PUT` (profiles, as before), `PUT …/name` (`name`), `PUT …/permissions` (`libraries`: IDs or null for all; `remote`). The device's own `GET /api/v1/plugins/users/profiles` also gives its name (`device`).

## Data

- The name is the core's existing device record; a rename stays when the flag is off. No schema change.
- `libraries` and `remote` are added to the device's entry in `plugins/users/profiles.json`. Each library is kept with the time it was added, and the entry with the device's, so a reused ID inherits nothing.
- A build without the flag neither reads nor writes the file. An earlier flag B build would drop the two new fields when it saves.
- An unreadable file opens no profile; saving again sets it aside, so **every device limit must be set again** (the dashboard says so).

## Limits

- Apps show a new name when they next ask for the profiles: at start, when switching, and on opening Settings.
- A request authorised in the instant before a change may still be answered.
- Libraries removed from a device may stay on its screen (and the TV's Watch Next row) until the app reloads; opening them fails.

Note: the library routes of the browser pages answer only on the server computer’s own listener; a paired device on the home network gets “not found” from them with the flag on or off.
