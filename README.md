# KS StreamFlix

> Part of the [KS-Suite](https://github.com/kumasumit/ks-suite).

A free, open-source home media server with its own apps. The server runs on macOS and Windows; the apps run on Android and Google TV; a browser on the server computer manages it. No account, no cloud, no subscription: media goes straight from your computer to your screen.

> This page describes the `dev` branch. The latest release, v1.3.1, predates TLS and PIN pairing: its apps sign in with a user name and password over plain HTTP. Where things stand: [Progress](specs/progress.md).

| | |
|---|---|
| **Server** | macOS and Windows (Kotlin/JVM, Ktor, SQLite, bundled LGPL FFmpeg) |
| **Apps** | Android phone and Google TV (Compose Multiplatform, playback through ks-utility's playback engine) |
| **Security** | TLS with the server's own key, PIN pairing, device revocation ([phase 1](specs/plan-phase1-security.md), not yet released) |
| **Phase 2** | Off in a normal build ([plan](specs/plan-phase2.md)): among others a separate macOS and Windows client, profiles, backup and remote access, behind build flags |

## Pairing a device

On the server computer open the dashboard (menu bar or notification area, **Open dashboard**), choose **Pair a device**, and enter the 4-digit PIN in the app.

## Getting started

```bash
git clone --recurse-submodules <repo-url> ks-streamflix
cd ks-streamflix
./gradlew check
./gradlew :desktop:mac:run
```

`./gradlew check` needs JDK 17 and Node 23.6 or later. Building the Android apps also needs `ANDROID_HOME`, NDK 27.3.13750724 and CMake 3.22.1 ([Playback engine](specs/playback-engine.md#how-it-is-added)). The specs start at [specs/index.md](specs/index.md).

## Release

Releases are cut by platform version tags after the owner's approval; see [App updates](specs/app-updates.md) and the suite release cycle.

## License

MIT. See [LICENSE](LICENSE).
