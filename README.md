# KS StreamFlix

> Part of the [KS-Suite](https://github.com/kumasumit/ks-suite).

A free, open-source home media server with its own apps. The server runs on macOS and Windows; the apps run on Android and Google TV; any browser on the server computer can manage it. No account, no cloud, no subscription: media goes straight from your computer to your screen.

| | |
|---|---|
| **Server** | macOS and Windows (Kotlin/JVM, Ktor, SQLite, bundled LGPL FFmpeg) |
| **Apps** | Android phone and Google TV (Compose Multiplatform, playback through KS JaiPlayer's playback module) |
| **Security** | TLS with the server's own key, PIN pairing, device revocation ([phase 1](specs/plan-phase1-security.md)) |

## Pairing a device

On the server computer open the dashboard (menu bar or notification area, **Open dashboard**), choose **Pair a device**, and enter the 4-digit PIN in the app.

## Getting started

```bash
git clone --recurse-submodules <repo-url> ks-streamflix
cd ks-streamflix
./gradlew check
./gradlew :desktop:mac:run
```

Building the Android apps needs `ANDROID_HOME`; the specs ([specs/index.md](specs/index.md)) have the details.

## Release

Releases are cut by platform version tags after the owner's approval; see [App updates](specs/app-updates.md) and the suite release cycle.

## License

MIT. See [LICENSE](LICENSE).
