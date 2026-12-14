---
type: Specification
title: Settings page with drop-downs and the profile drop-down
description: "Approved by the owner on 2026-12-14: every choice in the apps' Settings is a drop-down showing its current value, the profile is chosen from a drop-down with pictures, PIN locks and a Kids label, and a profile may carry a Hindi display name."
tags: [settings, profiles, languages, tv, responsive]
---

# Settings page with drop-downs and the profile drop-down

Approved by the owner on 2026-12-14 (about 20:00 IST). Applies to the four client apps: Google TV, Android phone, and the macOS and Windows desktop apps (the desktop client, and the server window's Settings, which shows the same page without the profile part). English and Hindi; every screen size, scale and text size ([responsive UI](https://github.com/kumasumit/ks-suite/blob/dev/specs/responsive-ui.md)); D-pad on the TV.

## The page

Four sections, in this order. Each row has its label on the left and its control on the right; in a narrow window or at a large text size the control wraps under the label, nothing is cut off.

| Section | Row | Control |
|---|---|---|
| Appearance | Language | Drop-down: System language "(English)" or "(हिंदी)", the language it resolves to now; English; हिंदी |
| | Theme | Drop-down: System default, Light, Dark |
| | Layout | Drop-down: Grid, List |
| Server and profile | Profile | The profile drop-down (below); only on a paired device of a server with profiles |
| | Server, device | Text, as before |
| | Servers, Sign out | Buttons |
| Playback | Skip intros automatically | Drop-down: On, Off |
| | Play next episode automatically | Drop-down: On, Off |
| | Screen rotation (phone only) | Drop-down: Follow the phone, Landscape for video, Keep upright, with the hint under it |
| App updates | Version, automatic check, Check for updates | As before: the switch and the buttons stay |

The desktop apps' "On this computer" section (start at login) follows App updates, unchanged.

- **Choices are drop-downs; actions stay buttons** (Servers, Sign out, Check for updates, Install).
- A drop-down shows its current value and a ▾. Opening it lists every choice with a check (✓) beside the chosen one. A choice applies at once and is remembered in the existing settings store, with the same keys and values as before (`language`, `theme`, `layout`, the playback keys, `screenRotation`): nothing about what a choice does changes.
- **TV and keyboard:** OK (Enter) opens the list with the focus on the chosen item; Up and Down move; OK picks and closes; Back (Escape) closes it unchanged. The focus returns to the drop-down after either. A list longer than about six items scrolls and keeps the focused item in view.
- **Touch and mouse:** a tap or click opens it; a tap outside closes it unchanged.
- On a TV the page opens with the focus on the Language drop-down.

## The profile drop-down

Replaces the separate "Switch profile" button in Settings. Home's profile button keeps opening "Who’s watching?" as before.

- The closed drop-down shows the active profile's picture (or coloured initial) and shown name.
- Each item: the profile's picture or coloured initial, its shown name, a lock icon when it has a PIN, a "Kids" label when it is a kids profile; the active one has the check.
- Choosing another profile without a PIN switches to it, as "Who’s watching?" does (Home opens as that profile). Choosing one with a PIN asks for its PIN with the existing PIN screen; it switches only when the PIN is right (the server checks it, with its lock after five wrong tries). Back from the PIN screen returns to Settings with nothing changed.
- **Manage profiles**, the last item, only when the active profile is the server's owner. Profiles are added and changed only on the server computer ([viewing profiles](viewing-profiles.md); the network administration excludes them, [network admin](network-admin.md)), so it opens a short note that says so: on the server computer, open the dashboard, then Profiles (a dialog with OK; the focus returns to the drop-down). Owner decision, 2026-12-14 about 20:40 IST: on the TV and the phone (and the desktop client) Manage profiles shows this note; profiles are not managed on a device. Nothing else changes for the owner on a device.
- **Kids profile:** a profile, other than the owner, with an age limit of 12 or less. The server sends it as `kids`; nothing new is stored.

## Display names in other languages

Each profile has an optional display name per language, for now Hindi: `displayNames`, a map from language code to name, for example `{"hi": "आरव"}`, so further languages can follow without a change of format.

- **Shown name:** where the app's language has a non-empty display name, that name; else the main (English) name. It is used wherever a profile's name is shown: the profile drop-down, "Who’s watching?", the PIN screen, Home's profile button, "Watching as". A profile's initials in its avatar follow the shown name (a Devanagari name shows its first letter with its vowel sign, आरव शाह: आ); its colour stays with the main name.
- **Editing:** the owner sets it on the server computer, in the dashboard's profile form: "Hindi name (optional)", hint "Leave empty to show the English name". Up to 60 characters, trimmed; empty removes it. Only the owner can set it (`PUT /api/v1/users/{id}`, `displayNames`; absent means unchanged).

### Data and compatibility

- Stored by the `users` plugin in its own file `names.json` (`{"version":1,"names":{"<user id>":{"created":<user created at>,"displayNames":{"hi":"…"}}}}`), written atomically, bound to the user's creation time like the profile pictures, so a reused ID inherits nothing. A missing file is no display names: a server upgraded from an older version needs no step and loses nothing; an older server never reads the file. An unreadable file is set aside and counts as empty. It is part of backups.
- API: `Profile` and `UserSettings` gain `displayNames` (default empty), `Profile` gains `owner` and `kids` (default false); `UserUpdate` gains `displayNames` (default null: unchanged). Every field is optional both ways: an older app ignores them, an older server sends none and the app shows the main name, no Manage profiles item and no Kids label.

## Tests

- Shown-name fallback (language with and without a display name, blank names, an unknown language) and the avatar initial.
- `names.json`: missing file, a saved name read back after a restart, a reused user ID, an unreadable file, an older server's API answer without the fields, and the new fields read by an older app's model.
- Drop-down state: the shown value, the check, OK opens and picks, Back closes unchanged with the focus back on the drop-down, a choice saved and applied, the long list scrolls.
- The PIN gate: choosing a PIN profile from Settings asks for the PIN, a wrong PIN does not switch, Back returns to Settings unchanged, a right PIN switches.
- English and Hindi language files pass the language check.
