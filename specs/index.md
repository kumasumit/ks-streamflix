---
okf_version: "0.2"
---

# Product specifications

* [Overview](overview.md) - What KS StreamFlix is for, the platforms it runs on and its tech stack.
* [DEV builds side by side with production](dev-variant.md) - How a DEV build of KS StreamFlix (-PksVariant=dev) installs and runs next to the production app on every platform without touching it.
* [KS HomeHub: Documents and offline downloads](plan-homehub.md) - Plan for after 1.8.0: the new display name KS HomeHub, a Documents library every client can read, and at most 5 protected offline downloads per category.
* [DEV test server](dev-test-server.md) - How to start the seeded DEV test server (SF-024) so device clients can be tested past pairing and sign-in.
* [Device test checklist for train 2B](test-train-2b.md) - What the device testers check for profiles, pairing, several servers, secure storage and home-network administration, against the seeded test servers.
* [Desktop client for macOS and Windows](desktop-client.md) - Phase 2, build flag A: the desktop app becomes KS StreamFlix Server, and a new KS StreamFlix client pairs by PIN and plays through ks-utility's playback engine on a pinned connection.
* [Viewing profiles](viewing-profiles.md) - Phase 2, build flag B: users are viewing profiles with the same IDs; a paired device chooses one it may use, with an optional PIN, and the server authorises every request by device and profile.
* [Pairing by QR code](qr-pairing.md) - Phase 2, behind its own QR flag, off in every build: phones and desktop clients pair with a QR code or its link, accepting only the server key it names and proving its one-time secret on that TLS connection; phase 2 pairs by PIN.
* [Keys and credentials in the secure store](secure-storage.md) - Phase 2, build flag B: the server's secrets and the apps' device credentials are moved to the macOS Keychain, Windows DPAPI or under the Android Keystore, and the plain files removed once the stored copy reads back.
* [Device names and permissions](device-permissions.md) - Phase 2, build flag B: the administrator renames a paired device and limits which profiles and libraries it may use and whether it may connect remotely; the server enforces it.
* [Administration from the home network](network-admin.md) - Phase 2, build flag B: a few administration tasks from a browser on the home network, off until a passphrase is set and it is turned on at the server computer.
* [Remote access, the server side](remote-listener.md) - Phase 2, build flag D: a separate, off-by-default TLS listener that answers only the API for paired devices allowed to connect remotely, the switch that stops it, and the hardening against guessing and logged secrets.
* [Home and away](endpoints.md) - Phase 2, build flag D: the server's signed list of addresses, how the apps find it at home or away over the pinned connection, and the dashboard's remote access steps, checks and test from outside.
* [Reconnecting to a paired server](reconnect.md) - A paired phone, TV or desktop client keeps working when its server's address changes, by finding the same server again on the home network and connecting over the pinned key.
* [Browser remote access](browser-remote.md) - Phase 2, build flag D: optional browsing and playing in a browser outside the home, with a publicly trusted certificate by ACME that renews unattended and sign-ins of its own.
* [Reaching the server through a VPN](vpn-guide.md) - How to use StreamFlix away from home through Tailscale, WireGuard or a router's VPN, with no port forwarding and nothing added to StreamFlix.
* [Several servers per client](several-servers.md) - Phase 2, build flag B: the phone, TV and desktop client apps keep several paired servers, each with its own pinned key, credential, addresses, profile choice and focus, and switch between them without pairing again.
* [Backup, restore and moving a server](backup-restore.md) - Phase 2, build flag C: daily and before-update backups of the server's data, restore from the dashboard, and a passphrase-encrypted export that moves the server to another computer, with clients refusing a second copy.
* [Drives, moved servers and network shares](drives.md) - Phase 2, build flag C: Locate Drive on the dashboard, the note about network shares, and how drives are validated.
* [Windows firewall rule](windows-firewall.md) - Phase 2, build flag C: on its first start the Windows server asks whether to add a firewall rule for private networks only, behind Windows' administrator prompt, and the dashboard offers it again.
* [Validation evidence](validation.md) - Phase 2, train 2E: every line of the architecture review's validation plan and every acceptance criterion of trains 2A to 2D, with today's evidence and what is still open.
* [App updates](app-updates.md) - How KS StreamFlix finds a newer version of itself on GitHub, shows it in Settings and installs it, using the suite's shared app-update helpers.
* [Settings page with drop-downs and the profile drop-down](settings-page.md) - Approved by the owner on 2026-12-14: every choice in the apps' Settings is a drop-down showing its current value, the profile is chosen from a drop-down with pictures, PIN locks and a Kids label, and a profile may carry a Hindi display name.

# Plans

* [Media server plan](media-server-plan.md) - The plan to turn KS StreamFlix into a free, open-source home media server with macOS, Windows, Android and Google TV apps: features, platforms, engines and libraries with their licences, and a staged roadmap.

* [Music plan](plan-music.md) - Music libraries in KS StreamFlix as plugins: scanning tags, albums and artists, playing on every app, with gapless playback and no new engine.
* [Photos plan](plan-photos.md) - Photo libraries in KS StreamFlix as plugins: folders and dates, thumbnails from the core's image service, slideshows on the TV, with EXIF read by the JDK.
* [Live TV and recording plan](plan-live-tv.md) - Live TV in KS StreamFlix as plugins: tuners and IPTV playlists, a programme guide from XMLTV, and recordings into a library, with FFmpeg for the streams.
* [Casting plan (DLNA and Chromecast)](plan-casting.md) - Playing StreamFlix items on other screens: as a DLNA/UPnP media server for smart TVs, and by handing items to KS Beam for DLNA renderers and Google Cast receivers.
* [Remote access plan](plan-remote-access.md) - Reaching the home server from outside the home safely: off by default, HTTPS with a certificate, sign-in hardening, and the ways in (port forwarding, a VPN, or a relay), with their trade-offs.
* [Per-platform optimization plan](plan-per-platform.md) - Approved plan for making each KS StreamFlix build (macOS, Windows, Android phone, Google TV) its own app tuned to its OS, with an audit of each build today and what changes per OS.
* [Phase 1 - server security and storage](plan-phase1-security.md) - The approved scope, design choices and acceptance criteria of StreamFlix phase 1 (server and security, no JaiPlayer change), taken from the owner-approved architecture review.
* [Audio and subtitle choice on film and episode pages](episode-page.md) - Approved by the owner on 2026-11-30: two buttons on a film or episode page open ks-utility's shared lists to choose the audio and subtitles playback starts with.
* [Playback engine on the phone and Google TV](playback-engine.md) - The built-in player of the Android and Google TV apps runs on KS JaiPlayer's playback module behind StreamFlix's own PlaybackEngine interface; what stays in StreamFlix and what the apps inherit.
* [KS JaiPlayer as the default player](plan-jaiplayer-default.md) - Approved plan for StreamFlix to play through KS JaiPlayer by default on every platform, with its fallbacks, the DEV variant, and what StreamFlix will later need from JaiPlayer.
* [Songs and Photos libraries](plan-songs-photos.md) - Approved by the owner on 2026-11-29: Photos (in phase 1) and Songs (after phase 2) as library kinds alongside Movies and Series.
* [Phase 2](plan-phase2.md) - Approved by the owner on 2026-11-29: the scope, order and acceptance criteria of phase 2, built without stopping after the phase 1 release, in five release trains.
* [Skip intro and Next episode](plan-skip-intro-next.md) - Approved by the owner on 2026-11-29, for phase 2: Skip intro, Skip recap and Next episode buttons, found from chapters or by comparing a season’s episodes on the server.
* [Progress](progress.md) - The checkpoint: production version, what is unreleased, what is left to adopt and the next action.
* [Issues](issues.md) - The ledger of KS StreamFlix issues found since 2026-11-30, each with its fixing commit and regression test.

# Policies

* [Constraints](constraints.md) - The platform constraints every change to KS StreamFlix must keep.
* [Measurements and Jellyfin benchmark](benchmarks.md) - How phase 2 train 2E measures StreamFlix, and how the same figures are taken for Jellyfin on the same computer and media; results are filled in when the runs are made.
* [Recorded measurements](quality-budgets.md) - The sizes and speeds the build measures and reports without failing, the stability tests, and the history of the former quality budgets.
* [Dependencies](dependencies.md) - Third-party dependencies are kept to the minimum; the order of preference and what must be reported for each new one.
* [Theme choice](theme.md) - How every KS StreamFlix interface with settings offers System default, Light and Dark under Settings, then Appearance, then Theme.
