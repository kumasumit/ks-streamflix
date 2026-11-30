---
type: Specification
title: Keys and credentials in the secure store
description: "Phase 2, build flag B: the server's secrets and the apps' device credentials are moved to the macOS Keychain, Windows DPAPI or under the Android Keystore, and the plain files removed once the stored copy reads back."
tags: [security, keys, keychain, dpapi, phase-2, flag-b]
---

# Keys and credentials in the secure store

Part of [train 2B](plan-phase2.md), behind `Trains.B`. With the flag off nothing changes. Code: `shared/secrets` (macOS and Windows) and `AndroidSettings`.

## The secrets and where each ends up

| Secret | Without flag B | With flag B |
|---|---|---|
| Server private key (`identity/server.p12`, encrypted) and its password (`identity/server.secret`) | both files, owner-only | password only in the store (`server.secret.sealed` holds the reference); `server.secret` holds a placeholder; the encrypted `.p12` stays |
| Stream-link secret (`stream-key`) | file | store only (`stream-key.sealed`) |
| TMDB API key (`plugins/tmdb/settings.json`) | in the JSON file | store only (`api-key.sealed`); removed from the JSON |
| [Browser remote](browser-remote.md) keys (`account.key`, `certificate.key`) | not built without B | store only (`*.key.sealed`) |
| Server window's credential (its owner session) | `java.util.prefs` | store only (`window/`); removed from the preferences |
| Desktop client's device credentials (`credential`, `credential-<n>`) | owner-only files | store only (`sealed/`) |
| Phone and TV device credentials | sealed with an Android Keystore key | the same; one still saved plain is replaced by the sealed form once that reads back |

Not protected, because nothing can be made of them: password, profile-PIN, session-token and device-credential hashes (database, `profiles.json`) and the [home-network administrator passphrase](network-admin.md)’s hash. Memory only: pairing PINs, QR secrets, dashboard and CSRF tokens, profile sessions.

## The stores

- **macOS:** a generic password in the login Keychain, service `com.ks.streamflix.keys` (`.dev.keys` for DEV; the client `<its bundle ID>.keys`), through `/usr/bin/security`. A value goes in on the standard input of `security -i` and comes out on its output, never in process arguments.
- **Windows:** DPAPI for the signed-in user through Windows PowerShell; the value goes through the process's pipes, its arguments hold only the fixed script. The reference file holds the protected blob.
- No new dependency; no secret in any log.

## The move, and failures

Decided by the orchestrator ([Phase 2](plan-phase2.md), B2): no opt-in file; a build with flag B moves the secrets itself.

- Automatic, at the first start (a secret not used at the start, when it is first read). A value is put into the store and read back; **only then is the plain file or value removed**. A leftover `remove-plain-keys` file does nothing.
- **A move that fails keeps the plain file**, whether the store is locked, refuses, does not answer within 20 s, gives back something else, or the file cannot be removed. The dashboard (browser, administrator) says the secure store did not work and that keys not moved are still in files; the server's window and output say so too (the client: its output only). The next start tries again.
- A plain copy found later (written by a restore, a new pairing or a change while the store failed) is the one that counts and is moved at the next read.
- A store that fails is left alone until the next start. After the move, the server does not start without its key, a new stream-link secret serves that run, TMDB is off and the apps show pairing; nothing is deleted or replaced.
- **Running a build without flag B afterwards, on the same data:** the server stops at start (the placeholder opens nothing, and no new identity is made); apps find no credential and ask to pair again (a pairing made that way counts and is moved by the next build with B); a new stream-link secret is made and TMDB has no key. There is no step that brings the plain files back. Builds with the flag off that never ran with it keep plain files, as before.
- Linux (CI, tests) has no store: the same as a refusing one. Tests use a fake store; one round trip uses the real one under a test-only service name and removes it.

## Acceptance

"No key or credential is in a plain file" ([plan](plan-phase2.md)) holds after the first start of a build with flag B, unless a move failed, which is shown.

## Limits

- The stores protect against reading the files (copies, backups, other users), not against programs running as the same user: they can ask `security` or DPAPI too.
- A copied data folder: on another computer or user the store cannot open the references, so the server there does not start. [Backup and restore](backup-restore.md) (flag C) never copies a reference and seals restored keys anew.
- The start waits for the store: on Windows about one PowerShell run per secret; a locked Keychain may show a dialog and delay the start.
- Android: if the Keystore refuses, the credential stays plain in the app's private preferences and a warning is logged; the apps' backup setting is unchanged.
