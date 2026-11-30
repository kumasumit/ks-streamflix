---
type: Specification
title: Backup, restore and moving a server
description: "Phase 2, build flag C: daily and before-update backups of the server's data, restore from the dashboard, and a passphrase-encrypted export that moves the server to another computer, with clients refusing a second copy."
tags: [backup, restore, security, identity, phase-2, flag-c]
---

# Backup, restore and moving a server

The first two items of [train 2C](plan-phase2.md) (the rest: [drives](drives.md)), behind `Trains.C` (`-Pstreamflix.trains=C`, off by default; `BackupPlugin(enabled = …)` and `AppViewModel(trainC = …)` take it as a default). With the flag off no file is read or written and nothing is added. Code: plugin `shared/plugins/backup`; clients `ServerCopies`.

## What is backed up

Only what the core and each plugin list (`StoredData`); never media files or caches. Databases are consistent copies (`VACUUM INTO`).

| Data | Kept backup | Encrypted export |
|---|---|---|
| Libraries, items, users (profiles), watch history, photo albums, playback marks | yes | yes |
| Server name, users' library and age rules, device grants, TMDB settings | yes | yes |
| Paired devices, password hashes | removed | yes |
| Profile PIN hashes | blanked (see below) | yes |
| Home-network administrator passphrase hash and switch | left out | yes |
| TMDB API key | removed | yes, also when only the secure store holds it |
| Server key and certificate, with the copy's number | left out | yes |
| Sign-in sessions, stream-link secret, secure-store references (`*.sealed`), the server window's credential | never | never |

## Kept backups

In `backups/` in the data folder, readable by this user only: `daily-…` (checked a minute after the start, then hourly; made when the last is a day old; the last of each of the 7 latest days that have one, then of 4 earlier weeks), `manual-…`, `before-update-…` (a database older than this build's schema, before anything opens it; if it fails the server does not start and nothing changes) and `before-restore-…` (5 of each). A failed backup removes nothing, and the dashboard says it failed. Retention is not configurable. The page says they do not protect against losing the computer.

## The file

`.ksbackup`, a zip as in the suite's [architecture standards](https://github.com/kumasumit/ks-suite/blob/dev/specs/architecture-standards.md): `manifest.json` (app ID, format 1, app version, platform, DEV or PROD, time, encrypted or not, each database's schema version, `integrity`; never a secret), `databases/<path>`, `settings.json`, `checksums.sha256`.

**Encrypted export:** `manifest.json`, `payload.enc`, `checksums.sha256`. The payload is a zip of the databases, settings and `identity.json`, sealed with AES-256-GCM; key by PBKDF2-HMAC-SHA256, 1,200,000 rounds, random 16-byte salt and 12-byte nonce; the manifest is authenticated with it. JDK only, no new dependency. Passphrase of 15 to 200 characters, 5 different; never stored or logged. Payload limit 512 MB (checked in memory); a file's contents 2 GB. ks-utility has no backup helper; this could move there when a second app needs it.

## Restore

On the server computer only (dashboard, administrator; never on the home network): a kept backup or an uploaded file.

1. **Check**, beside the data: format, app, DEV or PROD, checksums, passphrase, only known paths, database integrity, foreign keys, no triggers or views, schema not newer; older databases are migrated there. Any failure changes nothing.
2. **Preview and confirm.** Data is replaced, not merged. A file with the identity also needs "the old server is shut down". A file without it says **"Devices will need to pair again"** before anything changes, and points to the encrypted export, which keeps them paired ([Phase 2](plan-phase2.md), B3).
3. **Apply at the next start**, before anything opens the data: a `before-restore` backup, then the files change places, recorded in `restore/journal.json`. If that backup cannot be made (damaged data), the replaced files are kept in `backups/replaced-…`.
4. The replaced data is kept until the server **starts cleanly**. An interrupted or failed apply, or a start that does not finish, puts it back at once or at the next start (also if the cause was something else, such as a port in use; restore again then).

`backup.lock` allows only one running server per data folder to touch any of this.

## Identity

- **Without the encrypted export** the server gets a **new identity**, also on the same computer: devices pair again. Passwords must be set again; a profile that had a PIN stays closed until the administrator sets or removes its PIN. The administrator on the computer is not affected (dashboard token).
- **With it, the server moves:** same server ID, paired devices keep working. The copy gets a new number (`identity/instance`: the time of the restore, always above the exported one), sent as `instance` in `/info` and in discovery answers; a server never moved sends none.
- **Clients** (phone, TV, desktop client) remember the highest number met over the pinned connection and refuse a lower or missing one ("older copy"). At start, on switching, on returning to the app and after pairing they ask every address found by discovery or saved for that server, over the pinned connection; if a different number answers, they leave the server ("two computers are running this server"). The pairing stays. A new pairing, or removing the server, forgets the number.

## Secure store

References (`*.sealed`) are never copied. A restore sets the old ones aside and writes plain, owner-only files, which a build with flag B moves into this computer's store at that start, removing the files once they read back ([secure storage](secure-storage.md)). Copy a server with the export, not by copying its data folder.

## Limits and decisions to confirm

- The two-copies check runs beside the app's loading: the app may show the server for a moment (about two seconds) before leaving it. A copy that neither answers discovery nor sits at a saved address is not seen; an app that has only ever met the old server accepts it.
- An older app, or a build without flag C, checks nothing. Do not run a build without flag C on a moved server: it sends no number and is refused.
- Two restores of one export are two copies with different numbers.
- A restore needs Quit and open; changes made in between are replaced (they are in the `before-restore` backup).
- On a new computer an owner account is created first (setup), then replaced by the restore.
- Library folders keep their paths; one that is not found is pointed at its new place with [Locate Drive](drives.md).
- For the orchestrator: restoring a kept backup on the same computer also changes the identity (as the plan says); PIN-protected profiles stay closed rather than open without a PIN.
- Not tried on a real second computer, on Windows or with a real secure store.
