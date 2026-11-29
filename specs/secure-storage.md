---
type: Specification
title: Keys and credentials in the secure store
description: "Phase 2, build flag B: the server's secrets and the apps' device credentials are kept in the macOS Keychain, Windows DPAPI or under the Android Keystore, with the plain copies kept until an explicit step."
tags: [security, keys, keychain, dpapi, phase-2, flag-b]
---

# Keys and credentials in the secure store

Part of [train 2B](plan-phase2.md), behind `Trains.B`. With the flag off nothing changes. Code: `shared/secrets` (macOS and Windows) and `AndroidSettings`.

## The secrets and where each ends up

| Secret | Without flag B | With flag B | After the explicit step |
|---|---|---|---|
| Server private key (`identity/server.p12`, encrypted) and its password (`identity/server.secret`) | both files, owner-only | password also in the store; `server.secret.sealed` holds the reference | password only in the store; `server.secret` holds a placeholder; the encrypted `.p12` stays |
| Stream-link secret (`stream-key`) | file | also in the store (`stream-key.sealed`) | store only |
| TMDB API key (`plugins/tmdb/settings.json`) | in the JSON file | also in the store (`api-key.sealed`) | removed from the JSON |
| Server window's credential (its owner session) | `java.util.prefs` | also in the store (`window/`) | removed from the preferences |
| Desktop client's device credentials (`credential`, `credential-<n>`) | owner-only files | also in the store (`sealed/`) | store only |
| Phone and TV device credentials | sealed with an Android Keystore key | the same; one still saved plain is sealed once the sealed copy reads back | no step needed |

Not protected, because nothing can be made of them: password, profile-PIN, session-token and device-credential hashes (database, `profiles.json`) and the [home-network administrator passphrase](network-admin.md)’s hash. Memory only: pairing PINs, QR secrets, dashboard and CSRF tokens, profile sessions.

## The stores

- **macOS:** a generic password in the login Keychain, service `com.ks.streamflix.keys` (`.dev.keys` for DEV; the client `<its bundle ID>.keys`), through `/usr/bin/security`. A value goes in on the standard input of `security -i` and comes out on its output, never in process arguments.
- **Windows:** DPAPI for the signed-in user through Windows PowerShell; the value goes through the process's pipes, its arguments hold only the fixed script. The reference file holds the protected blob.
- No new dependency; no secret in any log.

## Migration, reversal and failures

- Automatic at start. A value is put into the store and read back; only a copy that reads back counts.
- **By default the plain copy stays and is the one that counts**, so a build without flag B starts on the same data folder with the same identity and pairings, and what it changes (a new pairing, signing out) is taken over. A kept credential that it removed stays removed.
- **The explicit step:** an empty file `remove-plain-keys` in the data folder (the server's, or the client's), then a restart. Plain copies are removed only after the read-back.
- **Undoing it:** delete that file and start a build with flag B once; the plain copies come back.
- While the step is in force, a build without flag B must not be used on the folder: the server stops at start (the placeholder opens nothing, and no new identity is made), apps ask to pair again, and it makes a new stream-link secret.
- A store that is locked, refuses or does not answer within 20 s is left alone until the next start. The plain copies keep everything working; the server's window and its output say so (the client: its output only). After the step, the server does not start without its key, a new stream-link secret serves that run, TMDB is off and the apps show pairing; nothing is deleted or replaced.
- Linux (CI, tests) has no store: the same as a refusing one. Tests use a fake store; one round trip uses the real one under a test-only service name and removes it.

## Acceptance

"No key or credential is in a plain file" ([plan](plan-phase2.md)) **holds on macOS and Windows only after the explicit step**. Until the owner takes it, or a later release makes it the default (once no build without flag B need run on the same data), the plain copies remain. For the orchestrator to decide.

## Limits

- The stores protect against reading the files (copies, backups, other users), not against programs running as the same user: they can ask `security` or DPAPI too.
- A copied data folder: on another computer or user the store cannot open the references; with the plain copies it seals them anew, after the step it cannot start. [Backup and restore](backup-restore.md) (flag C) never copies a reference and seals restored keys anew.
- The start waits for the store: on Windows about one PowerShell run per secret; a locked Keychain may show a dialog and delay the start.
- Android: if the Keystore refuses, the credential stays plain in the app's private preferences and a warning is logged; the apps' backup setting is unchanged.
