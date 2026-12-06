// The desktop client for macOS and Windows (phase 2, train A; specs/desktop-client.md): the shared
// app (shared/client) with PIN pairing, the server's key pinned on every request, and a player
// screen on ks-utility's playback engine (libVLC). The entry points and installers are in
// desktop/mac/client and desktop/windows/client. No server code. Exists only with the flag on.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

// The same exclusions as shared/server (see there): tests run the real server.
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath") }.configureEach {
    listOf("ktor-client-core", "ktor-client-core-jvm").forEach { exclude(group = "io.ktor", module = it) }
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    exclude(group = "org.jetbrains.compose.material", module = "material")
    exclude(group = "org.jetbrains.compose.material", module = "material-desktop")
}

// The code of the apps with their own player and PIN pairing, written once (shared/client).
sourceSets.main { kotlin.srcDir(rootProject.file("shared/client/src/playingMain/kotlin")) }
// SF-034: the automatic pairing file argument exists only in a DEV build; production compiles a function that names none.
val devBuild = providers.gradleProperty("ksVariant").orNull == "dev"
sourceSets.main { kotlin.srcDir(if (devBuild) "src/devPairMain/kotlin" else "src/prodPairMain/kotlin") }
if (devBuild) kotlin.sourceSets.getByName("test").kotlin.srcDir("src/devPairTest/kotlin")

dependencies {
    api(project(":shared:client"))
    api(libs.ks.playback.engine)
    implementation(project(":shared:pairing"))
    implementation(libs.ks.utility)
    implementation(compose.desktop.common)
    implementation(libs.compose.material3)
    implementation(libs.compose.resources)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
    // Drawing the screens off screen needs Compose's native graphics for this OS.
    testImplementation(compose.desktop.currentOs)
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
    testImplementation(testFixtures(project(":shared:server")))
    testImplementation(testFixtures(project(":shared:secrets")))
    testImplementation(project(":shared:plugins:watch-state"))
    testImplementation(project(":shared:plugins:media-info"))
    testImplementation(project(":shared:plugins:subtitles"))
    testImplementation(project(":shared:plugins:transcode"))
    testImplementation(project(":shared:plugins:playback-marks"))
    testImplementation(project(":shared:plugins:qr-pairing"))
    testImplementation(project(":shared:ffmpeg"))
}

tasks.test {
    useJUnitPlatform()
    systemProperty("streamflix.test.devBuild", devBuild.toString())
    // A failure on a CI runner says what it waited for.
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // The playback test plays through the bundled libVLC of this computer's app, and is skipped
    // without it. -Pstreamflix.vlc=<folder> tests another copy (a packaged app's resources/vlc).
    val os = if (System.getProperty("os.name").startsWith("Windows")) "windows" else "mac"
    val vlc = providers.gradleProperty("streamflix.vlc").orNull
        ?: rootProject.file("desktop/$os/client/build/vlc-resources/common/vlc").path
    systemProperty("streamflix.test.vlc", vlc)
    providers.gradleProperty("streamflix.screens").orNull?.let { systemProperty("streamflix.test.screens", it) }
}
