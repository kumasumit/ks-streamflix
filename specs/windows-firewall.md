---
type: Specification
title: Windows firewall rule
description: "Phase 2, build flag C: on its first start the Windows server asks whether to add a firewall rule for private networks only, behind Windows' administrator prompt, and the dashboard offers it again."
tags: [windows, firewall, phase-2, flag-c]
---

# Windows firewall rule

Owner's decision ([Phase 2](plan-phase2.md), B7), behind `Trains.C`, on Windows only. With the flag off, and on macOS, nothing shows, runs or is written. The installer template is unchanged; the installer adds no rule. Code: `desktop/windows` (`WindowsFirewall`, plugin `windows-firewall`), with the window's question in `shared/desktop`.

## Asking

- The server's window shows the question with "Add the rule" and "Don't add" until one is chosen. A start in the background asks when the window is opened; `--headless` never asks.
- "Don't add", a refused or unanswered administrator prompt (2 minutes) and an error are all kept as a "no" (`plugins/windows-firewall/answer` in the data folder): it does not ask again.
- The dashboard page `/plugins/windows-firewall` (administrator on the server computer) says whether StreamFlix added the rule for the current ports and offers to add it again. The prompt appears on that computer.

## The rule

- `netsh advfirewall firewall add rule name=… dir=in action=allow profile=private`, one rule for TCP (the home network port) and one for UDP (discovery). Never the public or domain profile.
- Names: `KS StreamFlix (home network)`; DEV `KS StreamFlix DEV (home network)`.
- Run by an elevated PowerShell (`Start-Process -Verb RunAs`) calling `netsh.exe` by its full path. The command is fixed: nothing anyone typed is in it, only the two port numbers.
- Nothing is changed or removed: no existing rule, and uninstalling leaves the rule.

## The installer opens the server to the local network (owner, 2026-12-06; replaces "private only" below)

After the 2026-12-06 matrix test the server was not found from the Mac, Pixel or TV: the laptop's Wi-Fi was Public, Windows had made block rules after its prompt was missed, and the installer added no rule (SF-033). Owner's decision: *"Should be able to see it even it is public. There's no need to make it private."*

- The **server's `.msi`** adds two inbound Allow rules for the server program (`<product>.exe`, for example `KS StreamFlix Server DEV (TCP)` and `(UDP)`): TCP for the server port and UDP for discovery, **profile Any** (Domain, Private and Public), **remote address `LocalSubnet`** only. Devices on the same network see the server; nothing beyond it does. On a Public network everything works as at home, with no step and no warning. PIN pairing and TLS protect the server as on any network.
- On install and upgrade the `.msi` first deletes every older rule of the server's own program path (SF-080): the two names it adds, the pre-rename names, the rules Windows made itself from its prompt ("KS StreamFlix, a home media server") and any other rule for that program path (`delete rule name=all program=…`). DEV and PROD paths differ, so neither touches the other, and no other program's rule is named. Uninstall removes only the two names.
- The rules are bound to the program, not to the ports, so `--port` changes need nothing. They are removed on uninstall (not during an upgrade, which adds them again).
- jpackage has no firewall step: `scripts/msi-firewall.ps1` adds the `CustomAction` and `InstallExecuteSequence` rows (netsh, deferred, elevated by the installer) to the finished `.msi` and checks them; Gradle runs it after `packageReleaseMsi` on Windows. The CI job installs the `.msi`, checks the two rules with `Get-NetFirewallRule` (inbound, allow, Any, LocalSubnet, one TCP and one UDP) and that uninstalling removes them.
- The runtime question of build flag C (below) remains for an app installed some other way; its rule stays private-only.
- **Not verified yet:** the first CI install of the patched `.msi`, and a client on the LAN reaching the server with the laptop's network on Public (laptop test of the next DEV build).

## Limits and decisions to confirm

- Ports, not the program: another program using these ports on a private network is also let in; a changed `--port` needs the rule added again. The remote-access ports of [train 2D](remote-listener.md) are not in it.
- Adding again makes a second rule of the same name. "Added" means StreamFlix added it, not that it is still there.
- A network Windows treats as public is not covered. A block rule made earlier from Windows' own firewall prompt still wins.
- Tests build and check the command and the asking with a fake runner (`WindowsFirewallTest`). **Not verified:** `netsh`, the administrator prompt, the window's question, any Windows computer.
