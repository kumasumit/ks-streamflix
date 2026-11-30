---
type: Specification
title: Overview
description: What KS StreamFlix is for, the platforms it runs on and its tech stack.
tags: [overview, platform, stack]
status: draft
---

# Overview

A free, open-source home media server: it scans the owner's video and photo folders and streams them to its own apps. The plan and roadmap: [Media server plan](media-server-plan.md). What is released and what is not: [Progress](progress.md).

| | |
|---|---|
| **Server** | macOS and Windows desktop apps (`desktop/mac`, `desktop/windows`); core in `shared/server`, every other feature a plugin in `shared/plugins` |
| **Clients** | Android phone and Google TV (separate apps since v1.1.0; one APK before), and browser pages served to the server computer |
| **Server stack** | Kotlin/JVM 17, Ktor on its Netty engine, SQLite through SQLDelight, `kotlinx.serialization`; the desktop apps bundle an LGPL FFmpeg ([constraints](constraints.md#server)) |
| **Client stack** | Kotlin Multiplatform and Compose Multiplatform (`shared/client`); on the phone and TV, playback through ks-utility's [playback engine](playback-engine.md) (Media3 inside) |
| **Desktop playback** | The desktop app has no player: videos open in KS JaiPlayer when installed, else in the browser |

- Package: `com.ks.streamflix`. Android minSdk 26, compile and target SDK 37.
- Stages 1 to 6 of the first plan are built and released from v1.0.0 on; the latest release is v1.3.1.
- On `dev`, unreleased: [phase 1](plan-phase1-security.md) (TLS, PIN pairing, device revocation; setup and browser pages on the server computer only), the bundled FFmpeg, and photo libraries.
- [Phase 2](plan-phase2.md) is on `dev` behind build flags that are off (`streamflix.trains` in `gradle.properties`), including a separate [desktop client](desktop-client.md) and the server renamed KS StreamFlix Server. Its evidence: [Validation](validation.md).
