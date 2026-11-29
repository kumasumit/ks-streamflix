---
type: Specification
title: Drives, moved servers and network shares
description: "Phase 2, build flag C: Locate Drive on the dashboard, the note about network shares, what the Windows firewall rule still needs, and how drives are validated."
tags: [storage, drives, restore, phase-2, flag-c]
---

# Drives, moved servers and network shares

The rest of [train 2C](plan-phase2.md), behind `Trains.C` (`WebPlugin(trainC = …)` and `LibraryService(movedServers = …)` take it as a default). With the flag off nothing here changes the dashboard, the scan or the installer. Finding a drive again by itself (another letter or mount point on the same system) is [phase 1](plan-phase1-security.md).

## Locate Drive

For a library folder that cannot be found: after a move between Windows and macOS, a restore onto another computer, or a drive whose volume is not recognised. On the server computer, administrator only.

- The dashboard marks each missing folder and links **Locate Drive**. The page takes the new folder (typed or browsed) and suggests folders on connected drives that have the same path inside the volume as the old one had (kept for Windows drives and for macOS volumes under `/Volumes`).
- **Match:** every item of the old folder must be in the new one, at the same path inside it with the same size and first and last megabyte, or under another name with the same size and those megabytes. Names are compared in one Unicode form. An item that was never fingerprinted needs the same path and size.
- **Accepted:** folder, volume and item paths change in one transaction; items keep their IDs, so watch history, marks and album membership stay; the library is scanned at once (new files are added).
- **Refused,** with the first files not found and nothing changed: any item missing; a folder that cannot be opened or overlaps another library folder; an old folder that is present.
- Nothing is removed and media files are only read. Up to 2 MB per item is read.

**Moved servers keep their items.** A Windows path means nothing to macOS: without flag C a scan there takes such items for deleted and removes them. With it they stay, unavailable, until located. Never run a build without flag C on data restored from Windows.

## Network shares

The add-library form says that shares may not report changes and are looked at every 6 hours (`folder-watch`), and the folder browser says when the folder shown is a share. Detection uses only the JDK: on macOS the file system type (SMB, NFS, AFP, WebDAV and the like); on Windows only `\\server\share` paths. **A share mapped to a Windows drive letter is not detected** (it reports NTFS); the general note covers it.

## Windows firewall rule: not built

The installer adds no rule, with the flag on or off ([constraints](constraints.md)). It cannot be done with a setting of this repository's build:

- Compose's MSI packaging runs `jpackage`, which has no firewall option. It passes its own `--resource-dir`, so a rule needs a replacement of jpackage's WiX source `main.wxs` for JDK 17, copied into that folder by a build step that only flag C adds.
- In it: a checkbox in the installer, unticked, that sets a property; elevated custom actions that add the rule only when it is set (`netsh advfirewall firewall add rule … dir=in action=allow program="[INSTALLDIR]<app>.exe" profile=private`, TCP and UDP) and remove it on uninstall. A silent install adds nothing; DEV and production name their own rule. Never the public or domain profile.
- Needed first: a decision on keeping a copy of the JDK's template (GPL-2.0 with the Classpath exception); the template and the WiX extensions jpackage allows, read on a Windows JDK (not checked: this Mac's JDK holds neither); a Windows machine to try the dialog, and CI checks that a silent install adds no rule and an uninstall leaves none. The shared release workflow runs the same Gradle task and should need no change (not checked).
- The alternative, if the orchestrator prefers it: the server app asks on its first start and adds the rule through a Windows administrator prompt. That is not the installer, so the plan would change.

## Validation

**Automated:** `LocateDriveTest` (both path styles on any system, renames, refusals, suggestions); `DiskImageDriveTest` (macOS: HFS+ and ExFAT disk images unplugged, plugged in again and mounted under another name; a copy on a second image located); `DriveTest` (missing folders, moved files, a simulated drive letter); `LocateDriveWebTest`. The disk image test passes without checking anything where images cannot be mounted, and says so in its output. Windows has no real-volume test.

**Owner's checklist for real drives** (a build with flag C; use a drive with a few films; mark one partly watched first). Nothing may disappear from a library at any step.

| # | Step | Expected | Mac | Windows |
|---|---|---|---|---|
| 1 | Unplug while idle (eject first on the Mac), wait a minute | Items listed as unavailable | ☐ | ☐ |
| 2 | Plug into the same port | Available again within a minute, progress kept | ☐ | ☐ |
| 3 | Unplug during playback, then plug in | A clear error; plays again afterwards | ☐ | ☐ |
| 4 | Plug into another port, and through a hub | Found by itself | ☐ | ☐ |
| 5 | Change the drive letter (Disk Management); on the Mac, rename the drive | Found by itself | ☐ | ☐ |
| 6 | Restart the computer with the drive unplugged, then plug it in | As step 2 | ☐ | ☐ |
| 7 | Sleep and wake with the drive attached | Still available | ☐ | ☐ |
| 8 | Copy the films to another drive, unplug the first, use Locate Drive | Accepted; progress kept | ☐ | ☐ |
| 9 | Locate Drive with a wrong folder, and with one film left out | Refused; nothing changes | ☐ | ☐ |
| 10 | Export on one system, restore on the other, move the drive, use Locate Drive | Libraries, history and marks are back | ☐ | ☐ |
| 11 | Add a folder on a network share; add a file from another computer | The note shows; the file appears after Scan or the rescan | ☐ | ☐ |

## Limits

- All or nothing: if some files were deleted or not copied, copy them (or remove the library). To confirm (orchestrator).
- Locate Drive is offered only for a missing folder. A folder that exists at the old path with other contents (for example another disk with the same letter on a new computer, where the volume is not the same) is scanned as before, which removes items not in it.
- Not tried: real drives, Windows, a move between real computers, large libraries, real network shares.
