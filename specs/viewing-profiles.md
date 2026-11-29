---
type: Specification
title: Viewing profiles
description: "Phase 2, build flag B: users are viewing profiles with the same IDs; a paired device chooses one it may use, with an optional PIN, and the server authorises every request by device and profile."
tags: [profiles, security, phase-2, flag-b]
---

# Viewing profiles

First item of [train 2B](plan-phase2.md), behind `Trains.B` (`-Pstreamflix.trains=B`, off by default; `UsersPlugin(profiles = …)` and `AppViewModel(trainB = …)` take it as a default). With the flag off nothing changes.

## Rules

- The users **are** the profiles, with the same IDs: watch progress, continue watching, libraries and age limits stay attached. Nothing is copied, so there is no migration step that can fail or repeat.
- A device may use the profile it was paired for (always) and those the administrator ticks for it. A migrated or newly paired device therefore starts with that one only.
- The administrator is the owner on the server computer (dashboard token): only there are profiles added, renamed, limited, given PINs or removed, and devices allowed more. The owner is also a profile; on a device it is never the administrator.
- A device chooses a profile and gets a random profile session (kept in memory, hashed): it ends after 30 minutes without a request, after 24 hours, on choosing again, on a restart, on revocation, on removal, and when the administrator changes the profile's PIN or takes it from the device. Ending it closes the device's streams.
- Every device request needs the credential and `X-StreamFlix-Profile`; without a live session it answers 403 `profiles.error.select`. Library access and age limits are the core's access rule for that profile. Stream links and conversions name the profile and work only while its session lives.
- PIN: optional, 4 to 8 digits, PBKDF2 hash only. A profile the device may not use is refused before the PIN is read. Five wrong tries lock the profile for 5 minutes, doubling to at most 1 hour; counted before checking and kept across restarts; a right PIN or a new one clears it.
- Removing the profile a device was paired for revokes that device, as before.

## API

`/api/v1/plugins/users/profiles` (absent without the flag: 404, and the apps go straight home): `GET` the device's profiles; `POST {id}/session`; `DELETE session`. Administrator: `PUT {id}/pin`, `PUT devices/{id}`.

## Data

Only `plugins/users/profiles.json` is new (PINs, further profiles per device, and the [device permissions](device-permissions.md)), owner-readable, replaced atomically. Entries carry the user's or device's creation time, so a reused ID inherits nothing. A build without the flag never reads it; the core's schema is unchanged. If it cannot be read, no profile opens until the administrator saves again, and the file is set aside.

## Apps

After pairing and at every start a paired app asks "Who's watching?", the focus on the last profile; Home and Settings switch. Another viewer than last time clears the remembered focus and the TV's Watch Next entries.

## Limits

- A build without the flag ignores PINs and further profiles: each device is its paired user again.
- Apps without profiles are refused by a server with them (generic error).
- A profile added with flag B has an unknown random password: no browser sign-in. Existing passwords stay and still sign in on the server computer; the dashboard hides password fields.
- [Device names and permissions](device-permissions.md) and [QR pairing](qr-pairing.md) are built.
