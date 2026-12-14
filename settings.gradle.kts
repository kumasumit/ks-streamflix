pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ks-streamflix"

// Generic KS-Suite helpers, from the pinned submodule (com.ks:utility).
includeBuild("ks-utility/kotlin")
// ks-utility's playback engine (com.ks:playback-engine, specs/playback-module.md there), a build of
// its own: the phone and Google TV player.
includeBuild("ks-utility/kotlin/playback-engine")
// ks-utility’s shared player screen (com.ks:playback-ui, specs/playback-ui.md there), for the phone and TV.
includeBuild("ks-utility/kotlin/playback-ui")
// ks-utility's safe document parsing and chunked AES-GCM storage (com.ks:file-engine, specs/file-engine.md there).
includeBuild("ks-utility/kotlin/file-engine")
// Its Android PDF renderer (com.ks:file-engine-android: android.graphics.pdf.PdfRenderer), for the phone and TV.
includeBuild("ks-utility/kotlin/file-engine-android")

include(":shared:api", ":shared:server", ":shared:pairing")
include(":shared:ffmpeg", ":shared:secrets")
include(":shared:plugins:web", ":shared:plugins:watch-state", ":shared:plugins:discovery")
include(":shared:plugins:media-info", ":shared:plugins:subtitles", ":shared:plugins:local-metadata", ":shared:plugins:tmdb", ":shared:plugins:transcode", ":shared:plugins:users", ":shared:plugins:folder-watch", ":shared:plugins:frame-posters", ":shared:plugins:photos", ":shared:plugins:songs", ":shared:plugins:documents", ":shared:plugins:playback-marks", ":shared:plugins:qr-pairing", ":shared:plugins:network-admin", ":shared:plugins:backup", ":shared:plugins:remote-access")
include(":shared:client", ":shared:desktop")
include(":desktop:mac", ":desktop:windows")
include(":mobile:android", ":tv:google-tv")
// Phase 2, train A (specs/desktop-client.md): the desktop client, a second macOS and Windows app on
// the playback engine. Without the flag these projects do not exist.
val trains = providers.gradleProperty("streamflix.trains").orElse("").get()
// Phase 2, train D (specs/browser-remote.md): browser remote access, with the ACME library. Without
// the flag the project does not exist, so no app carries it.
if (trains.split(',').any { it.trim().equals("D", ignoreCase = true) }) include(":shared:plugins:browser-remote")
if (trains.split(',').any { it.trim().equals("A", ignoreCase = true) }) {
    include(":shared:desktop-client", ":desktop:mac:client", ":desktop:windows:client")
}
