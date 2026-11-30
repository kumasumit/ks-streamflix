// Plugin `songs` (specs/plan-songs-photos.md): what music files say about themselves, and their
// albums in playing order. Not yet listed by any app.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":shared:ffmpeg"))
    // The JSON reader ffprobe's answer is read with.
    implementation(project(":shared:api"))
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
