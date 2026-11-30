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

## Limits and decisions to confirm

- Ports, not the program: another program using these ports on a private network is also let in; a changed `--port` needs the rule added again. The remote-access ports of [train 2D](remote-listener.md) are not in it.
- Adding again makes a second rule of the same name. "Added" means StreamFlix added it, not that it is still there.
- A network Windows treats as public is not covered. A block rule made earlier from Windows' own firewall prompt still wins.
- Tests build and check the command and the asking with a fake runner (`WindowsFirewallTest`). **Not verified:** `netsh`, the administrator prompt, the window's question, any Windows computer.
