---
type: Specification
title: Browser remote access
description: "Phase 2, build flag D: optional browsing and playing in a browser outside the home, with a publicly trusted certificate by ACME that renews unattended and sign-ins of its own."
tags: [remote-access, browser, security, certificates, phase-2, flag-d]
---

# Browser remote access

Last part of [train 2D](plan-phase2.md) (S6), behind `Trains.D`, with B as for the [remote listener](remote-listener.md). Code: plugin `shared/plugins/browser-remote`; core `BrowserListener`. Off until turned on.

**Without D** the module does not exist (`settings.gradle.kts`): the server apps compile an empty list (`shared/browser-remote-wiring`) and carry no ACME code or library. **With D and without B** it adds nothing, opens no port, contacts nobody and reads and writes no file.

## Turning it on

Dashboard page `/plugins/browser-remote`, administrator on the server computer only: the public name or internet IP address (`:port` if browsers use another than 443), the two ports, and a box accepting the Let's Encrypt Subscriber Agreement (linked, `https://letsencrypt.org/repository/`; the page fetches nothing). Only then is the authority contacted, and only while it stays on. Turning off forgets the acceptance.

| Port on the computer | Default | Router forwards | What it is |
|---|---|---|---|
| Browser port | home port + 3 (8745, DEV 8755) | the public port, usually 443 | HTTPS with the public certificate |
| Certificate check | home port + 4 (8746, DEV 8756) | 80 | plain HTTP, open only while an order runs |

**Stop remote access** (this page, [the paired apps' page](remote-listener.md), the dashboard's first page, the menu bar and tray) is one switch: it closes this port and the paired apps' port, ends every connection and conversion made there, interrupts a running order, and saves both as off.

## The certificate

- **Checked before it is asked for** ([Phase 2](plan-phase2.md), B4): the name must lead to the server's internet address, compared with the one the administrator typed (optional box "Your internet address") and those this computer's own adapters hold. Only the system's name lookup is used; no outside service is asked for the address. A name that cannot be looked up, has only home addresses or differs is refused with a message, the authority hears nothing, and it is looked up again after 5 minutes (no backoff); turning it on again looks at once. An IP address given as the name is not looked up; only a typed address that differs refuses it.
- ACME through acme4j, **HTTP-01** check. No e-mail address is sent. The account key is ECDSA P-256; every certificate gets a new P-256 key.
- A domain name, a dynamic DNS name or the owner's domain: the authority's default profile. An internet IP address: its `shortlived` profile (160 hours), the only one Let's Encrypt gives addresses. Home names and private addresses are refused.
- Looked at every minute. **Renewal** starts with a third of the life left (about 53 hours for 160, 30 days for 90). New connections get the new certificate; open ones go on, nothing restarts.
- After a failure the next order waits 1 h, doubling to 12 h; a restart keeps the wait; turning it on again asks no sooner than 15 minutes after a failure. After a success, no order for 1 h.
- The check port answers only `GET /.well-known/acme-challenge/<token>` for the running order (32 connections, 20 s each).
- The browser port is open only with a certificate that is valid now, fits the key and names the typed name; an expired one closes it until a new one arrives. A restart serves the kept one without contacting anyone.
- Keys (`account.key`, `certificate.key`) are kept [as the other secrets are](secure-storage.md): moved into the secure store, their files removed once the stored copy reads back. A key the store does not give: nothing replaced, nobody asked.

## Sign-ins

- Made by the administrator on the server computer, each for one user: a name, and a password the server makes (20 characters of 31, about 99 bits), shown once. Only its PBKDF2 hash is kept. User passwords, profile PINs, device credentials and the computer's sessions open nothing here.
- 5 wrong from one address lock it for 15 min, doubling up to 16 h; 50 wrong an hour from all lock every new sign-in until the hour passes. Checked one at a time. In memory.
- Session cookie `__Host-sf_remote` (`_dev` for DEV): Secure, HttpOnly, SameSite=Strict. 4 hours idle, 12 hours at most; 4 per sign-in, 32 in all; hashed, in memory (a restart signs everyone out).
- Sign-out, a new password, removing the sign-in or its user end its connections and conversions (at once, or at the next check, 5 s).

## What answers

A listener of its own, deny by default, with the [remote listener's connection and request limits](remote-listener.md) (no trusted proxies: `X-Forwarded-For` is never read).

| Listed | Routes |
|---|---|
| Open | `/` (leads to `/browser`), `GET` and `POST /browser/sign-in`, `GET /browser/lang` |
| Signed in | `/browser`, `/browser/library/{id}`, `/browser/watch/{id}`, `POST /browser/sign-out` |
| Core | `GET` item details, images, stream |
| Subtitles | list, tracks |
| Conversions | start, files, stop (the files only for the sign-in that started them) |

Everything else is "not found": setup, dashboard, administration, pairing, password sign-in, `/api/v1/info`, library and item lists as API, stream links, signed home and remote addresses, the other listeners' pages. No page names a folder, a device or an address of the computer.

- The user's libraries and age limit hold on every request. The owner's sign-in sees all libraries and manages nothing.
- `Host` must be the certificate's name. Every change needs `Origin` equal to that site, and a CSRF token: in the form, or the header `X-StreamFlix-CSRF`.
- Pages: no store, no framing, a content policy that runs only the page's own script (nonce).
- The browser pages exist on no other listener.

## Backups

Keys, certificate and "on" are never in a backup and are set aside by a restore. Sign-ins (hashes) are only in an encrypted backup.

## Limits

- Behind a router's NAT the internet IPv4 address cannot be known on this computer: with the box empty, any internet address the name leads to passes. A typed address that has since changed refuses the next order until it is corrected or cleared. A home router that answers its own name with a home address ("split DNS") is refused.
- Behind CGNAT it cannot work over IPv4. Port 80 of the internet address must reach this computer at every renewal.
- The sign-in lockout for all addresses lets anyone block new sign-ins for an hour.
- The browser pages have no watch progress, continue watching, Skip intro or Next episode.
- A paused film may have its connection closed after 30 s of stalled writing; the browser asks again.
- The certificate's public logs show the name or address.
- Renewal does not ask the authority's renewal information (ARI), so an early revocation by the authority is not noticed.

## Not built

- **Provider APIs** (DNS-01, a certificate without port 80, and updating a dynamic DNS name): not in phase 2 ([Phase 2](plan-phase2.md), B4). The owner keeps the name up to date (router DDNS or their own domain) or uses an IP certificate; a provider API needs its own decision. TLS-ALPN-01 (port 443 instead of 80) is not built either.

## Verification

Tests (`BrowserRemoteTest`, loopback only) use a fake ACME server in the test process that checks signatures and the HTTP-01 answer; a week of renewal is simulated with the test's clock; the name lookup is faked.

**Not verified:** Let's Encrypt (production or staging), an IP certificate really issued, a domain, a forwarded port 80 or 443, another network, a real week unattended, any real browser (Safari, Chrome, Firefox; HLS and cookies there), Windows, a packaged app, the menu bar and tray item by hand. The [plan](plan-phase2.md)'s acceptance for the browser is therefore open.
