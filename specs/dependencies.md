---
type: Policy
title: Dependencies
description: Third-party dependencies are kept to the minimum; the order of preference and what must be reported for each new one.
tags: [dependencies, gradle, policy]
---

# Dependencies

Third-party dependencies are kept to the minimum.

- Add a dependency only when writing it ourselves would be unreasonable or unsafe. Order of preference: the Kotlin and Android standard libraries or a small amount of our own code; then a library already in `gradle/libs.versions.toml` (AndroidX and Compose bring many); a new one last. Ask the owner before adding one, and keep the release APK under 15 MB ([Constraints](constraints.md)).
- Always use a maintained library for TLS, cryptography and other security-critical code. Never hand-write those.
- Declare every dependency and its version in the version catalog `gradle/libs.versions.toml`; never write a version in a `build.gradle.kts`. Take only the artifacts used, not a whole BOM family for convenience.
- No dependency for convenience alone (networking wrappers, test helpers, small utilities): write those by hand.
- No analytics, crash-reporting or ad SDKs, ever.
- Libraries named in the other specs are candidates, not commitments. Justify each at the stage that first needs it.
- Every new dependency is reported with the reason it is needed and what it adds to the dependency tree (`./gradlew :app:dependencies`), and recorded in `specs/log.md` in the same commit.
- `ks-utility`, the suite's own generic utilities, is a dependency of this app: a git submodule at `ks-utility/`, pinned to a commit and included as a Gradle build (`com.ks:utility`). It is first-party and has no third-party dependencies. Generic helpers go there; application-specific code stays here. How it is wired: `ks-utility/specs/usage.md`.
- ks-utility's playback engine (`com.ks:playback-engine`, first-party, from KS JaiPlayer; owner's decision 2026-11-29) is the player engine of the phone and Google TV apps, built from the `ks-utility` submodule. It adds no third-party library (Media3, its HLS part, Compose and kotlinx were here already, and now come through it) and brings FFmpeg's AC-3 / E-AC-3 decoder (LGPL-2.1). See [Playback engine](playback-engine.md). The macOS app carries Apple silicon code only: Intel libraries inside `skiko`, `sqlite-jdbc` and netty jars are removed when it is packaged.
- ks-utility's player screen (`com.ks:playback-ui`, first-party; owner's decision 2026-11-30) in the phone and Google TV apps, with its test kit in their tests. It adds only Compose Multiplatform libraries the apps already use.
- Phase 1 security (2026-11-29): `ktor-server-netty` replaces `ktor-server-cio` (CIO has no TLS listener); it brings Netty 4.2. Bouncy Castle `bcprov-jdk18on` and `bcpkix-jdk18on` 1.82 (MIT-style licence) make the server certificate and run J-PAKE pairing, in the server and (`bcprov`) the Android apps. Never hand-written cryptography beyond the key derivation (HKDF, RFC 5869) and message framing around them.
- Phase 2, flag A (2026-11-30): the [desktop client](desktop-client.md) takes the playback engine too. With it come only what the engine brings: its desktop part, JNA 5.19.1 (Apache-2.0 or LGPL) and libVLC 3.0.24 with its LGPL plugins (LGPL-2.1+, downloaded from VideoLAN at build time, SHA-256 checked, licence and plugin list inside the app), and the engine's video layer built from its source with Xcode's clang. Bouncy Castle (`bcprov`) for pairing was here already. The server app takes none of the playback parts.
- Phase 2, flag D (2026-11-30): [browser remote access](browser-remote.md) takes acme4j (`org.shredzone.acme4j:acme4j-client` 5.1.0, Apache-2.0; named in the owner-approved plan) in the plugin `browser-remote`, which only the macOS and Windows server apps include and which exists only with the flag. It brings jose4j 0.9.6 (Apache-2.0); slf4j-api and Bouncy Castle were here already (acme4j's own Bouncy Castle is excluded, so the catalog's 1.82 stays). Added jars: acme4j 164 KB, jose4j 300 KB (about 0.45 MB), plus the plugin. No further Java module (`jdeps`: `java.base`, `java.net.http`). The monthly dependency watch covers both.
